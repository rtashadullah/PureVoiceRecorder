#pragma once

#include "RingBuffer.h"

#include <atomic>
#include <cstdint>
#include <fstream>
#include <string>
#include <thread>
#include <vector>

class WavFileWriter {
public:
    WavFileWriter();
    ~WavFileWriter();

    // Starts the background writer thread and opens a WAV file for 16-bit mono PCM.
    // Returns true on success.
    bool start(const std::string& path, int32_t sampleRate);

    // Signals the writer to drain remaining samples and stop. Safe to call multiple times.
    void stop();

    bool isRunning() const { return running_.load(std::memory_order_acquire); }

    // Producer-side: enqueue samples for writing. May drop if buffer is full (should not happen).
    size_t enqueue(const float* samples, size_t count);

    uint64_t framesWritten() const { return framesWritten_.load(std::memory_order_acquire); }
    const std::string& lastError() const { return lastError_; }

private:
    void writerLoop();
    bool writeHeader(int32_t sampleRate);
    bool finalizeHeader();

    static int16_t floatToPcm16(float v);

    std::ofstream out_;
    std::string path_;
    int32_t sampleRate_ = 48000;
    std::atomic<bool> running_{false};
    std::atomic<bool> stopRequested_{false};
    std::atomic<uint64_t> framesWritten_{0};
    std::thread thread_;
    SpscFloatRingBuffer ring_;
    std::string lastError_;
};
