#include "AudioEngine.h"

#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstring>

// RNNoise C API
extern "C" {
#include "rnnoise.h"
}

#define LOG_TAG "PureVoiceEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
constexpr int kVerifyRingSeconds = 6;
}

AudioEngine::AudioEngine()
    : verifyRing_(AudioEngine::kSampleRate * kVerifyRingSeconds) {
    frameAccum_.assign(kFrameSize, 0.0f);
    rnnoiseIn_.assign(kFrameSize, 0.0f);
    rnnoiseOut_.assign(kFrameSize, 0.0f);
    gatedFrame_.assign(kFrameSize, 0.0f);
    frameAccumCount_ = 0;

    rnnoiseState_ = rnnoise_create(nullptr);
    if (!rnnoiseState_) {
        LOGE("Failed to create RNNoise state");
        lastError_ = "Failed to create RNNoise state";
    } else {
        LOGI("RNNoise state created");
    }
}

AudioEngine::~AudioEngine() {
    stop();
    if (rnnoiseState_) {
        rnnoise_destroy(rnnoiseState_);
        rnnoiseState_ = nullptr;
    }
}

bool AudioEngine::start(int32_t usbDeviceId, const std::string& outputWavPath) {
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (running_.load(std::memory_order_acquire)) {
        LOGW("start() called while already running");
        return true;
    }

    lastError_.clear();
    usbDeviceId_ = usbDeviceId;
    frameAccumCount_ = 0;
    std::fill(frameAccum_.begin(), frameAccum_.end(), 0.0f);
    verifyRing_.clear();
    currentGain_.store(1.0f, std::memory_order_release);
    currentLevel_.store(0.0f, std::memory_order_release);

    if (!writer_.start(outputWavPath, kSampleRate)) {
        lastError_ = "WAV writer failed to start: " + writer_.lastError();
        return false;
    }

    if (!openStream(usbDeviceId)) {
        writer_.stop();
        return false;
    }

    auto result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        lastError_ = std::string("Failed to start stream: ") + oboe::convertToText(result);
        LOGE("%s", lastError_.c_str());
        closeStream();
        writer_.stop();
        return false;
    }

    running_.store(true, std::memory_order_release);
    LOGI("Audio engine started. usbDeviceId=%d sampleRate=%d", usbDeviceId, sampleRate_);
    return true;
}

void AudioEngine::stop() {
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (!running_.load(std::memory_order_acquire) && !stream_) {
        // Still ensure writer is stopped.
        writer_.stop();
        return;
    }

    running_.store(false, std::memory_order_release);

    if (stream_) {
        // requestStop is OK even if not started; stop() waits for callback drain.
        stream_->requestStop();
        stream_->close();
        stream_.reset();
    }

    // Stop writer after stream is closed so no more samples arrive.
    writer_.stop();
    LOGI("Audio engine stopped");
}

bool AudioEngine::openStream(int32_t usbDeviceId) {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Input);
    builder.setPerformanceMode(oboe::PerformanceMode::LowLatency);
    builder.setSharingMode(oboe::SharingMode::Exclusive);
    builder.setFormat(oboe::AudioFormat::Float);
    builder.setChannelCount(kChannelCount);
    builder.setSampleRate(kSampleRate);
    builder.setInputPreset(oboe::InputPreset::Unprocessed);
    builder.setDataCallback(this);
    builder.setErrorCallback(static_cast<oboe::AudioStreamErrorCallback*>(this));

    // Bind to specific USB device if provided.
    if (usbDeviceId >= 0) {
        builder.setDeviceId(usbDeviceId);
    }

    oboe::Result result = builder.openStream(stream_);
    if (result != oboe::Result::OK || !stream_) {
        lastError_ = std::string("Failed to open input stream: ") + oboe::convertToText(result);
        LOGE("%s", lastError_.c_str());
        stream_.reset();
        return false;
    }

    sampleRate_ = stream_->getSampleRate();
    if (sampleRate_ != kSampleRate) {
        LOGW("Stream sample rate %d differs from requested %d. RNNoise expects 48kHz; continuing but quality may be affected.", sampleRate_, kSampleRate);
        // We still run; for USB mics 48kHz is almost always supported. If not, the app will still record.
    }

    // Log stream info.
    LOGI("Opened stream: deviceId=%d sampleRate=%d framesPerBurst=%d format=%d",
         stream_->getDeviceId(), stream_->getSampleRate(), stream_->getFramesPerBurst(),
         static_cast<int>(stream_->getFormat()));
    return true;
}

void AudioEngine::closeStream() {
    if (stream_) {
        stream_->close();
        stream_.reset();
    }
}

oboe::DataCallbackResult AudioEngine::onAudioReady(
        oboe::AudioStream* /*audioStream*/,
        void* audioData,
        int32_t numFrames) {

    if (!running_.load(std::memory_order_relaxed)) {
        return oboe::DataCallbackResult::Stop;
    }

    const float* input = static_cast<const float*>(audioData);
    if (input == nullptr || numFrames <= 0) {
        return oboe::DataCallbackResult::Continue;
    }

    // Accumulate into 480-sample frames for RNNoise.
    int32_t offset = 0;
    while (offset < numFrames) {
        const int32_t remainingInFrame = kFrameSize - static_cast<int32_t>(frameAccumCount_);
        const int32_t available = numFrames - offset;
        const int32_t toCopy = std::min(remainingInFrame, available);

        std::memcpy(&frameAccum_[frameAccumCount_], input + offset, static_cast<size_t>(toCopy) * sizeof(float));
        frameAccumCount_ += static_cast<size_t>(toCopy);
        offset += toCopy;

        if (frameAccumCount_ == static_cast<size_t>(kFrameSize)) {
            processFrame(frameAccum_.data(), gatedFrame_.data());

            // Update level meter from processed (gated) audio.
            updateLevel(gatedFrame_.data(), static_cast<size_t>(kFrameSize));

            // Enqueue processed audio for WAV writer (SPSC, lock-free).
            writer_.enqueue(gatedFrame_.data(), static_cast<size_t>(kFrameSize));

            // Enqueue denoised-but-ungated? We want verification on denoised signal.
            // We already wrote gated audio; for verification we push the denoised signal
            // BEFORE gating so the verifier hears the user's voice even when gate is closing.
            // That is handled inside processFrame by pushing to verifyRing_.

            frameAccumCount_ = 0;
        }
    }

    return oboe::DataCallbackResult::Continue;
}

void AudioEngine::processFrame(const float* inFrame, float* outFrame) {
    const bool nsEnabled = noiseSuppressionEnabled_.load(std::memory_order_relaxed);
    const bool speakerLock = speakerLockEnabled_.load(std::memory_order_relaxed);
    const bool bypassGate = bypassSpeakerGate_.load(std::memory_order_relaxed);

    // 1) Noise suppression (RNNoise)
    if (nsEnabled && rnnoiseState_ != nullptr) {
        // Scale float [-1,1] to [-32768,32767] for RNNoise.
        for (int i = 0; i < kFrameSize; ++i) {
            float s = inFrame[i];
            if (s > 1.0f) s = 1.0f;
            if (s < -1.0f) s = -1.0f;
            rnnoiseIn_[i] = s * 32768.0f;
        }
        // rnnoise_process_frame expects float arrays of FRAME_SIZE.
        rnnoise_process_frame(rnnoiseState_, rnnoiseOut_.data(), rnnoiseIn_.data());
        // Scale back to [-1,1].
        for (int i = 0; i < kFrameSize; ++i) {
            float s = rnnoiseOut_[i] / 32768.0f;
            if (s > 1.0f) s = 1.0f;
            if (s < -1.0f) s = -1.0f;
            rnnoiseOut_[i] = s;
        }
    } else {
        // Bypass: copy input directly.
        std::memcpy(rnnoiseOut_.data(), inFrame, static_cast<size_t>(kFrameSize) * sizeof(float));
    }

    // 2) Push denoised signal to verification ring (for speaker verifier).
    // This is non-blocking; if full, we drop oldest by overwriting is not possible in SPSC,
    // so we just drop the write (verifier will catch up).
    verifyRing_.write(rnnoiseOut_.data(), static_cast<size_t>(kFrameSize));

    // 3) Speaker gate (smooth gain attenuation).
    float gain = currentGain_.load(std::memory_order_relaxed);
    float targetGain = 1.0f;

    if (speakerLock && !bypassGate) {
        const float sim = targetSimilarity_.load(std::memory_order_relaxed);
        const float threshold = similarityThreshold_.load(std::memory_order_relaxed);

        if (sim >= threshold) {
            targetGain = 1.0f;
        } else {
            // Soft attenuation based on how far below threshold.
            // Map similarity [0, threshold] -> gain [0.0, 0.25]
            const float ratio = (threshold > 0.001f) ? clamp01(sim / threshold) : 0.0f;
            targetGain = 0.0f + (ratio * 0.25f);
        }
    } else {
        targetGain = 1.0f;
    }

    // Smooth gain to avoid clicks.
    const float coeff = (targetGain > gain) ? kAttack : kRelease;
    gain = gain + coeff * (targetGain - gain);
    // Clamp tiny drift.
    if (std::fabs(gain - targetGain) < 0.0005f) gain = targetGain;
    currentGain_.store(gain, std::memory_order_relaxed);

    for (int i = 0; i < kFrameSize; ++i) {
        outFrame[i] = rnnoiseOut_[i] * gain;
    }
}

void AudioEngine::updateLevel(const float* samples, size_t count) {
    // RMS level, smoothed.
    float sumSq = 0.0f;
    for (size_t i = 0; i < count; ++i) {
        sumSq += samples[i] * samples[i];
    }
    const float rms = std::sqrt(sumSq / static_cast<float>(count));
    const float prev = currentLevel_.load(std::memory_order_relaxed);
    // Fast attack, slow release for meter.
    const float coeff = (rms > prev) ? 0.3f : 0.05f;
    const float next = prev + coeff * (rms - prev);
    currentLevel_.store(next, std::memory_order_relaxed);
}

void AudioEngine::onErrorAfterClose(oboe::AudioStream* /*audioStream*/, oboe::Result error) {
    LOGE("Stream error after close: %s", oboe::convertToText(error));
    if (error == oboe::Result::ErrorDisconnected) {
        // Mark as not running; Kotlin side polls isRunning() and also watches USB disconnect.
        running_.store(false, std::memory_order_release);
        lastError_ = "Audio input device disconnected";
    }
}

void AudioEngine::setNoiseSuppressionEnabled(bool enabled) {
    noiseSuppressionEnabled_.store(enabled, std::memory_order_release);
}

void AudioEngine::setSpeakerLockEnabled(bool enabled) {
    speakerLockEnabled_.store(enabled, std::memory_order_release);
}

void AudioEngine::setTargetSimilarity(float similarity) {
    targetSimilarity_.store(clamp01(similarity), std::memory_order_release);
}

void AudioEngine::setSimilarityThreshold(float threshold) {
    similarityThreshold_.store(clamp01(threshold), std::memory_order_release);
}

void AudioEngine::setBypassSpeakerGate(bool bypass) {
    bypassSpeakerGate_.store(bypass, std::memory_order_release);
}

size_t AudioEngine::readVerificationSamples(float* out, size_t count) {
    if (out == nullptr || count == 0) return 0;
    return verifyRing_.read(out, count);
}

float AudioEngine::clamp01(float v) {
    if (v < 0.0f) return 0.0f;
    if (v > 1.0f) return 1.0f;
    return v;
}
