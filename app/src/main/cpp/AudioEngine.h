#pragma once

#include "RingBuffer.h"
#include "WavFileWriter.h"

#include <oboe/Oboe.h>
#include <jni.h>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

// Forward declare RNNoise state to avoid including rnnoise.h in header consumers.
struct DenoiseState;

class AudioEngine : public oboe::AudioStreamDataCallback,
                    public oboe::AudioStreamErrorCallback {
public:
    AudioEngine();
    ~AudioEngine() override;

    // Called from UI thread via JNI.
    bool start(int32_t usbDeviceId, const std::string& outputWavPath);
    void stop();

    // Oboe callback (audio thread). No allocations, no locks.
    oboe::DataCallbackResult onAudioReady(
            oboe::AudioStream* audioStream,
            void* audioData,
            int32_t numFrames) override;

    void onErrorAfterClose(oboe::AudioStream* audioStream, oboe::Result error) override;

    // Controls (thread-safe, lock-free atomics).
    void setNoiseSuppressionEnabled(bool enabled);
    void setSpeakerLockEnabled(bool enabled);
    void setTargetSimilarity(float similarity); // 0..1, from Kotlin verifier
    void setSimilarityThreshold(float threshold); // 0..1
    void setBypassSpeakerGate(bool bypass); // when no voiceprint enrolled

    bool isRunning() const { return running_.load(std::memory_order_acquire); }
    float getCurrentLevel() const { return currentLevel_.load(std::memory_order_relaxed); }
    float getCurrentGain() const { return currentGain_.load(std::memory_order_relaxed); }
    uint64_t getFramesRecorded() const { return writer_.framesWritten(); }
    const std::string& getLastError() const { return lastError_; }
    int32_t getSampleRate() const { return sampleRate_; }
    int32_t getUsbDeviceId() const { return usbDeviceId_; }

    // Pull denoised samples for speaker verification (called from Kotlin background thread).
    // Returns number of samples written into out.
    size_t readVerificationSamples(float* out, size_t count);

private:
    bool openStream(int32_t usbDeviceId);
    void closeStream();
    void processFrame(const float* inFrame, float* outFrame);
    void updateLevel(const float* samples, size_t count);
    static float clamp01(float v);

    static constexpr int kSampleRate = 48000;
    static constexpr int kChannelCount = 1;
    static constexpr int kFrameSize = 480; // 10ms @ 48kHz (RNNoise requirement)

    std::mutex streamMutex_; // protects stream open/close/start/stop only (never used in callback)
    std::shared_ptr<oboe::AudioStream> stream_;

    DenoiseState* rnnoiseState_ = nullptr;

    // Pre-allocated buffers used by audio callback only.
    std::vector<float> frameAccum_;
    size_t frameAccumCount_ = 0;
    std::vector<float> rnnoiseIn_;  // 480 floats (scaled to int16 range)
    std::vector<float> rnnoiseOut_; // 480 floats
    std::vector<float> gatedFrame_; // 480 floats

    // Verification tap ring buffer (producer: audio callback, consumer: Kotlin polling thread).
    // 5 seconds capacity is plenty for 500ms windows with overlap.
    SpscFloatRingBuffer verifyRing_;

    WavFileWriter writer_;

    std::atomic<bool> running_{false};
    std::atomic<bool> noiseSuppressionEnabled_{true};
    std::atomic<bool> speakerLockEnabled_{false};
    std::atomic<bool> bypassSpeakerGate_{true}; // true when no enrollment exists
    std::atomic<float> targetSimilarity_{0.0f};
    std::atomic<float> similarityThreshold_{0.65f};
    std::atomic<float> currentGain_{1.0f};
    std::atomic<float> currentLevel_{0.0f};

    int32_t usbDeviceId_ = -1;
    int32_t sampleRate_ = kSampleRate;
    std::string lastError_;

    // Gain smoothing constants
    static constexpr float kAttack = 0.08f;  // how fast gate opens
    static constexpr float kRelease = 0.02f; // how fast gate closes
};
