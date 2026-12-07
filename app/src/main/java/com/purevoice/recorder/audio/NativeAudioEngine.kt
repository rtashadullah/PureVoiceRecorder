package com.purevoice.recorder.audio

/**
 * JNI bridge to the C++ Oboe + RNNoise + WAV writer engine.
 * All methods are thread-safe on the native side unless noted.
 */
class NativeAudioEngine {

    companion object {
        init {
            System.loadLibrary("purevoice_engine")
        }
    }

    // Lifecycle
    external fun nativeStart(usbDeviceId: Int, outputPath: String): Boolean
    external fun nativeStop()
    external fun nativeIsRunning(): Boolean
    external fun nativeDestroy()

    // Controls
    external fun nativeSetNoiseSuppressionEnabled(enabled: Boolean)
    external fun nativeSetSpeakerLockEnabled(enabled: Boolean)
    external fun nativeSetTargetSimilarity(similarity: Float)
    external fun nativeSetSimilarityThreshold(threshold: Float)
    external fun nativeSetBypassSpeakerGate(bypass: Boolean)

    // State / telemetry
    external fun nativeGetCurrentLevel(): Float
    external fun nativeGetCurrentGain(): Float
    external fun nativeGetFramesRecorded(): Long
    external fun nativeGetLastError(): String
    external fun nativeGetSampleRate(): Int

    /**
     * Pulls denoised mono float samples from the engine's verification ring buffer.
     * Call from a background thread. Returns number of samples actually read.
     */
    external fun nativeReadVerificationSamples(outArray: FloatArray, maxSamples: Int): Int
}
