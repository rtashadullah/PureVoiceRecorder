#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <vector>

/**
 * Single-producer single-consumer lock-free ring buffer for float samples.
 * The producer (Oboe audio callback) writes samples; the consumer (writer thread) reads them.
 *
 * Capacity is rounded up to a power of two for cheap masking.
 */
class SpscFloatRingBuffer {
public:
    explicit SpscFloatRingBuffer(size_t capacitySamples)
        : mask_(roundUpPow2(capacitySamples) - 1),
          buffer_(mask_ + 1, 0.0f),
          writeIndex_(0),
          readIndex_(0) {}

    SpscFloatRingBuffer(const SpscFloatRingBuffer&) = delete;
    SpscFloatRingBuffer& operator=(const SpscFloatRingBuffer&) = delete;

    size_t capacity() const { return buffer_.size(); }

    size_t availableToRead() const {
        const size_t w = writeIndex_.load(std::memory_order_acquire);
        const size_t r = readIndex_.load(std::memory_order_relaxed);
        return w - r;
    }

    size_t availableToWrite() const {
        return capacity() - availableToRead();
    }

    // Producer only. Returns number of samples written.
    size_t write(const float* data, size_t count) {
        const size_t w = writeIndex_.load(std::memory_order_relaxed);
        const size_t r = readIndex_.load(std::memory_order_acquire);
        const size_t freeSpace = capacity() - (w - r);
        const size_t toWrite = count < freeSpace ? count : freeSpace;
        if (toWrite == 0) return 0;

        const size_t pos = w & mask_;
        const size_t first = std::min(toWrite, capacity() - pos);
        std::memcpy(&buffer_[pos], data, first * sizeof(float));
        if (toWrite > first) {
            std::memcpy(&buffer_[0], data + first, (toWrite - first) * sizeof(float));
        }
        writeIndex_.store(w + toWrite, std::memory_order_release);
        return toWrite;
    }

    // Consumer only. Returns number of samples read.
    size_t read(float* out, size_t count) {
        const size_t w = writeIndex_.load(std::memory_order_acquire);
        const size_t r = readIndex_.load(std::memory_order_relaxed);
        const size_t available = w - r;
        const size_t toRead = count < available ? count : available;
        if (toRead == 0) return 0;

        const size_t pos = r & mask_;
        const size_t first = std::min(toRead, capacity() - pos);
        std::memcpy(out, &buffer_[pos], first * sizeof(float));
        if (toRead > first) {
            std::memcpy(out + first, &buffer_[0], (toRead - first) * sizeof(float));
        }
        readIndex_.store(r + toRead, std::memory_order_release);
        return toRead;
    }

    void clear() {
        const size_t w = writeIndex_.load(std::memory_order_acquire);
        readIndex_.store(w, std::memory_order_release);
    }

private:
    static size_t roundUpPow2(size_t v) {
        if (v < 1024) v = 1024;
        size_t p = 1;
        while (p < v) p <<= 1;
        return p;
    }

    const size_t mask_;
    std::vector<float> buffer_;
    std::atomic<size_t> writeIndex_;
    std::atomic<size_t> readIndex_;
};
