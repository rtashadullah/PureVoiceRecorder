#include "WavFileWriter.h"

#include <android/log.h>
#include <algorithm>
#include <chrono>
#include <cstring>

#define LOG_TAG "WavFileWriter"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
constexpr int kBitsPerSample = 16;
constexpr int kChannels = 1;
constexpr size_t kRingCapacitySamples = 48000 * 10; // 10 seconds of float buffer
constexpr size_t kChunkSamples = 1024;
}

WavFileWriter::WavFileWriter() : ring_(kRingCapacitySamples) {}

WavFileWriter::~WavFileWriter() {
    stop();
}

bool WavFileWriter::start(const std::string& path, int32_t sampleRate) {
    stop();
    path_ = path;
    sampleRate_ = sampleRate;
    framesWritten_.store(0, std::memory_order_release);
    stopRequested_.store(false, std::memory_order_release);
    ring_.clear();
    lastError_.clear();

    out_.open(path_, std::ios::binary | std::ios::out | std::ios::trunc);
    if (!out_.is_open()) {
        lastError_ = "Failed to open file for writing: " + path_;
        LOGE("%s", lastError_.c_str());
        return false;
    }

    if (!writeHeader(sampleRate_)) {
        lastError_ = "Failed to write WAV header";
        LOGE("%s", lastError_.c_str());
        out_.close();
        return false;
    }

    running_.store(true, std::memory_order_release);
    try {
        thread_ = std::thread(&WavFileWriter::writerLoop, this);
    } catch (const std::exception& e) {
        running_.store(false, std::memory_order_release);
        out_.close();
        lastError_ = std::string("Failed to start writer thread: ") + e.what();
        LOGE("%s", lastError_.c_str());
        return false;
    }

    LOGI("Started WAV writer: %s @ %d Hz", path_.c_str(), sampleRate_);
    return true;
}

void WavFileWriter::stop() {
    if (!running_.load(std::memory_order_acquire) && !thread_.joinable()) {
        // Ensure file is closed if we failed mid-start.
        if (out_.is_open()) {
            out_.close();
        }
        return;
    }

    stopRequested_.store(true, std::memory_order_release);
    if (thread_.joinable()) {
        thread_.join();
    }
    running_.store(false, std::memory_order_release);

    if (out_.is_open()) {
        finalizeHeader();
        out_.flush();
        out_.close();
        LOGI("WAV finalized. Frames written: %llu", (unsigned long long)framesWritten_.load());
    }
}

size_t WavFileWriter::enqueue(const float* samples, size_t count) {
    if (!running_.load(std::memory_order_acquire)) return 0;
    return ring_.write(samples, count);
}

void WavFileWriter::writerLoop() {
    std::vector<float> floatBuf(kChunkSamples);
    std::vector<int16_t> pcmBuf(kChunkSamples);

    while (true) {
        const bool stopping = stopRequested_.load(std::memory_order_acquire);
        size_t readCount = ring_.read(floatBuf.data(), floatBuf.size());

        if (readCount > 0) {
            for (size_t i = 0; i < readCount; ++i) {
                pcmBuf[i] = floatToPcm16(floatBuf[i]);
            }
            out_.write(reinterpret_cast<const char*>(pcmBuf.data()),
                       static_cast<std::streamsize>(readCount * sizeof(int16_t)));
            if (!out_.good()) {
                LOGE("Error writing WAV data");
                lastError_ = "Error writing WAV data";
                break;
            }
            framesWritten_.fetch_add(readCount, std::memory_order_release);
        } else if (stopping) {
            // No more data and stop requested: drain complete.
            break;
        } else {
            // No data right now; sleep briefly to avoid busy spin.
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        }
    }

    // Drain any remaining samples after stop was requested.
    while (true) {
        size_t readCount = ring_.read(floatBuf.data(), floatBuf.size());
        if (readCount == 0) break;
        for (size_t i = 0; i < readCount; ++i) {
            pcmBuf[i] = floatToPcm16(floatBuf[i]);
        }
        out_.write(reinterpret_cast<const char*>(pcmBuf.data()),
                   static_cast<std::streamsize>(readCount * sizeof(int16_t)));
        if (!out_.good()) {
            LOGE("Error writing WAV data during drain");
            break;
        }
        framesWritten_.fetch_add(readCount, std::memory_order_release);
    }
}

bool WavFileWriter::writeHeader(int32_t sampleRate) {
    // Standard 44-byte PCM WAV header. Sizes are initialized to 0 and finalized on stop().
    const int32_t byteRate = sampleRate * kChannels * (kBitsPerSample / 8);
    const int16_t blockAlign = static_cast<int16_t>(kChannels * (kBitsPerSample / 8));
    const uint32_t dataChunkSize = 0;
    const uint32_t riffChunkSize = 36 + dataChunkSize;

    out_.write("RIFF", 4);
    out_.write(reinterpret_cast<const char*>(&riffChunkSize), 4);
    out_.write("WAVE", 4);

    out_.write("fmt ", 4);
    const uint32_t fmtChunkSize = 16;
    const uint16_t audioFormat = 1; // PCM
    const uint16_t numChannels = static_cast<uint16_t>(kChannels);
    const uint32_t sampleRateU = static_cast<uint32_t>(sampleRate);
    const uint16_t bitsPerSample = static_cast<uint16_t>(kBitsPerSample);
    out_.write(reinterpret_cast<const char*>(&fmtChunkSize), 4);
    out_.write(reinterpret_cast<const char*>(&audioFormat), 2);
    out_.write(reinterpret_cast<const char*>(&numChannels), 2);
    out_.write(reinterpret_cast<const char*>(&sampleRateU), 4);
    out_.write(reinterpret_cast<const char*>(&byteRate), 4);
    out_.write(reinterpret_cast<const char*>(&blockAlign), 2);
    out_.write(reinterpret_cast<const char*>(&bitsPerSample), 2);

    out_.write("data", 4);
    out_.write(reinterpret_cast<const char*>(&dataChunkSize), 4);

    return out_.good();
}

bool WavFileWriter::finalizeHeader() {
    if (!out_.is_open()) return false;

    const uint64_t frames = framesWritten_.load(std::memory_order_acquire);
    const uint64_t dataBytes64 = frames * static_cast<uint64_t>(kChannels) * (kBitsPerSample / 8);
    // WAV uses 32-bit sizes; clamp if someone records absurdly long.
    const uint32_t dataChunkSize = static_cast<uint32_t>(std::min<uint64_t>(dataBytes64, 0xFFFFFFFFu));
    const uint32_t riffChunkSize = 36u + dataChunkSize;

    out_.seekp(4, std::ios::beg);
    out_.write(reinterpret_cast<const char*>(&riffChunkSize), 4);
    out_.seekp(40, std::ios::beg);
    out_.write(reinterpret_cast<const char*>(&dataChunkSize), 4);
    out_.seekp(0, std::ios::end);
    return out_.good();
}

int16_t WavFileWriter::floatToPcm16(float v) {
    if (v > 1.0f) v = 1.0f;
    if (v < -1.0f) v = -1.0f;
    // Scale to int16 range. Use 32767 for symmetry.
    const float scaled = v * 32767.0f;
    return static_cast<int16_t>(scaled);
}
