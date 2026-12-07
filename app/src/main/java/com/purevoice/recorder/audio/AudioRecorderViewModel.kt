package com.purevoice.recorder.audio

import android.app.Application
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.purevoice.recorder.data.RecordingItem
import com.purevoice.recorder.data.RecordingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

enum class RecorderMode {
    IDLE,
    RECORDING,
    ENROLLING
}

data class UiState(
    val usbMicName: String? = null,
    val usbConnected: Boolean = false,
    val usbDeviceId: Int? = null,
    val allowBuiltinMicForTesting: Boolean = false,

    val isModelAvailable: Boolean = false,
    val isVoiceprintEnrolled: Boolean = false,

    val mode: RecorderMode = RecorderMode.IDLE,
    val isRecording: Boolean = false,
    val isEnrolling: Boolean = false,
    val elapsedMs: Long = 0L,

    val noiseSuppressionEnabled: Boolean = true,
    val speakerLockEnabled: Boolean = false,
    val similarityThreshold: Float = 0.65f,
    val currentSimilarity: Float = 0f,
    val currentLevel: Float = 0f,
    val currentGain: Float = 1f,

    val enrollmentProgress: Float = 0f,
    val enrollmentStatus: String = "",

    val recordings: List<RecordingItem> = emptyList(),
    val currentlyPlayingPath: String? = null,
    val isPlaying: Boolean = false,

    val statusMessage: String? = null,
    val errorMessage: String? = null
)

class AudioRecorderViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "AudioRecorderVM"
        private const val LEVEL_POLL_MS = 50L
        private const val VERIFY_WINDOW_SAMPLES = 24000 // 500ms @ 48kHz
        private const val VERIFY_HOP_SAMPLES = 12000 // 250ms overlap
        private const val ENROLL_DURATION_MS = 7000L
    }

    private val app: Application = application
    private val usbTracker = UsbAudioTracker(application)
    private val engine = NativeAudioEngine()
    private val speakerVerifier = SpeakerVerifier(application)
    private val recordingsRepo = RecordingsRepository(application)

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private var levelJob: Job? = null
    private var verifyJob: Job? = null
    private var enrollmentJob: Job? = null
    private var timerJob: Job? = null

    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var currentOutputFile: File? = null

    init {
        usbTracker.start()
        observeUsb()
        refreshModelAndEnrollmentState()
        refreshRecordings()

        // Ensure engine defaults match UI defaults
        engine.nativeSetNoiseSuppressionEnabled(_uiState.value.noiseSuppressionEnabled)
        engine.nativeSetSpeakerLockEnabled(_uiState.value.speakerLockEnabled)
        engine.nativeSetSimilarityThreshold(_uiState.value.similarityThreshold)
        engine.nativeSetBypassSpeakerGate(true)
    }

    private fun observeUsb() {
        viewModelScope.launch {
            usbTracker.connectedUsbMic.collect { mic ->
                _uiState.update {
                    it.copy(
                        usbMicName = mic?.productName,
                        usbConnected = mic != null,
                        usbDeviceId = mic?.deviceId
                    )
                }
                // If USB disconnected mid-session, stop recording/enrollment.
                if (mic == null && (_uiState.value.isRecording || _uiState.value.isEnrolling)) {
                    val allowBuiltin = _uiState.value.allowBuiltinMicForTesting
                    if (!allowBuiltin) {
                        handleDeviceDisconnected()
                    }
                }
            }
        }
        viewModelScope.launch {
            usbTracker.allowBuiltinMicForTesting.collect { allow ->
                _uiState.update { it.copy(allowBuiltinMicForTesting = allow) }
            }
        }
    }

    fun refreshRecordings() {
        viewModelScope.launch(Dispatchers.IO) {
            val items = recordingsRepo.listRecordings()
            _uiState.update { it.copy(recordings = items) }
        }
    }

    fun refreshModelAndEnrollmentState() {
        viewModelScope.launch(Dispatchers.IO) {
            val modelAvailable = speakerVerifier.isModelAvailable()
            val enrolled = speakerVerifier.hasEnrolledVoiceprint()
            _uiState.update {
                it.copy(
                    isModelAvailable = modelAvailable,
                    isVoiceprintEnrolled = enrolled
                )
            }
            engine.nativeSetBypassSpeakerGate(!enrolled)
        }
    }

    fun setAllowBuiltinMicForTesting(allow: Boolean) {
        usbTracker.setAllowBuiltinMicForTesting(allow)
    }

    fun setNoiseSuppressionEnabled(enabled: Boolean) {
        _uiState.update { it.copy(noiseSuppressionEnabled = enabled) }
        engine.nativeSetNoiseSuppressionEnabled(enabled)
    }

    fun setSpeakerLockEnabled(enabled: Boolean) {
        val enrolled = _uiState.value.isVoiceprintEnrolled
        val canEnable = enabled && enrolled
        _uiState.update { it.copy(speakerLockEnabled = canEnable) }
        engine.nativeSetSpeakerLockEnabled(canEnable)
        if (enabled && !enrolled) {
            _uiState.update { it.copy(statusMessage = "Enroll your voice first to use Speaker Lock.") }
        }
    }

    fun setSimilarityThreshold(value: Float) {
        val clamped = value.coerceIn(0.40f, 0.95f)
        _uiState.update { it.copy(similarityThreshold = clamped) }
        engine.nativeSetSimilarityThreshold(clamped)
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    fun startRecording() {
        if (_uiState.value.mode != RecorderMode.IDLE) return
        val deviceId = usbTracker.resolveInputDeviceId()
        if (deviceId == null) {
            _uiState.update { it.copy(errorMessage = "USB microphone not connected. Plug in a USB mic to record.") }
            return
        }

        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) { recordingsRepo.createNewRecordingFile() }
            val started = startEngine(deviceId, file.absolutePath)
            if (!started) {
                val err = engine.nativeGetLastError()
                _uiState.update { it.copy(errorMessage = "Failed to start recording: $err", mode = RecorderMode.IDLE, isRecording = false) }
                withContext(Dispatchers.IO) { if (file.exists() && file.length() <= 44) file.delete() }
                return@launch
            }

            currentOutputFile = file
            _uiState.update {
                it.copy(
                    mode = RecorderMode.RECORDING,
                    isRecording = true,
                    elapsedMs = 0L,
                    errorMessage = null,
                    statusMessage = "Recording..."
                )
            }
            startLevelPolling()
            startVerificationLoop()
            startTimer()
        }
    }

    fun stopRecording() {
        if (_uiState.value.mode != RecorderMode.RECORDING) return
        viewModelScope.launch {
            stopTimer()
            stopVerificationLoop()
            stopLevelPolling()
            withContext(Dispatchers.IO) { engine.nativeStop() }
            val file = currentOutputFile
            currentOutputFile = null
            _uiState.update {
                it.copy(
                    mode = RecorderMode.IDLE,
                    isRecording = false,
                    currentLevel = 0f,
                    currentGain = 1f,
                    currentSimilarity = 0f,
                    statusMessage = if (file != null) "Saved: ${file.name}" else "Recording stopped."
                )
            }
            refreshRecordings()
        }
    }

    fun startEnrollment() {
        if (_uiState.value.mode != RecorderMode.IDLE) return
        if (!_uiState.value.isModelAvailable) {
            _uiState.update { it.copy(errorMessage = "Speaker model not found. Place speaker_embedding.onnx in app/src/main/assets/ and rebuild.") }
            return
        }
        val deviceId = usbTracker.resolveInputDeviceId()
        if (deviceId == null) {
            _uiState.update { it.copy(errorMessage = "USB microphone not connected. Plug in a USB mic to enroll.") }
            return
        }

        val job = viewModelScope.launch {
            val tempFile = File(app.cacheDir, "enrollment_temp.wav")
            try {
                val started = startEngine(deviceId, tempFile.absolutePath)
                if (!started) {
                    val err = engine.nativeGetLastError()
                    _uiState.update { it.copy(errorMessage = "Failed to start enrollment: $err") }
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        mode = RecorderMode.ENROLLING,
                        isEnrolling = true,
                        enrollmentProgress = 0f,
                        enrollmentStatus = "Recording voice sample...",
                        errorMessage = null,
                        statusMessage = null
                    )
                }

                // During enrollment we do not gate by speaker lock.
                engine.nativeSetBypassSpeakerGate(true)
                engine.nativeSetSpeakerLockEnabled(false)

                startLevelPolling()
                // Collect denoised samples from the verification ring for embedding.
                val collected = ArrayList<Float>(48000 * 8)
                val chunk = FloatArray(4800) // 100ms chunks
                val startMs = System.currentTimeMillis()
                var lastProgressUpdate = 0L

                while (isActive) {
                    val now = System.currentTimeMillis()
                    val elapsed = now - startMs
                    val progress = (elapsed.toFloat() / ENROLL_DURATION_MS.toFloat()).coerceIn(0f, 1f)
                    if (now - lastProgressUpdate >= 100L) {
                        _uiState.update { it.copy(enrollmentProgress = progress) }
                        lastProgressUpdate = now
                    }
                    // Drain available samples from the engine ring.
                    var drainedSomething = false
                    while (true) {
                        val read = engine.nativeReadVerificationSamples(chunk, chunk.size)
                        if (read <= 0) break
                        drainedSomething = true
                        for (i in 0 until read) collected.add(chunk[i])
                    }
                    if (!drainedSomething) delay(20) else delay(10)
                    if (elapsed >= ENROLL_DURATION_MS) break
                }

                stopLevelPolling()
                withContext(Dispatchers.IO) { engine.nativeStop() }

                _uiState.update { it.copy(enrollmentStatus = "Extracting voiceprint...", enrollmentProgress = 1f) }

                val samples = collected.toFloatArray()
                val embedding = withContext(Dispatchers.Default) {
                    speakerVerifier.extractEmbedding(samples, sampleRateHz = 48000)
                }

                if (embedding == null || embedding.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            mode = RecorderMode.IDLE,
                            isEnrolling = false,
                            enrollmentProgress = 0f,
                            enrollmentStatus = "",
                            errorMessage = "Could not extract voiceprint. Make sure speaker_embedding.onnx is a compatible speaker-embedding model and speak clearly for the full 7 seconds."
                        )
                    }
                    engine.nativeSetBypassSpeakerGate(!speakerVerifier.hasEnrolledVoiceprint())
                    return@launch
                }

                val saved = withContext(Dispatchers.IO) { speakerVerifier.saveEnrollment(embedding) }
                if (!saved) {
                    _uiState.update {
                        it.copy(
                            mode = RecorderMode.IDLE,
                            isEnrolling = false,
                            enrollmentProgress = 0f,
                            enrollmentStatus = "",
                            errorMessage = "Failed to save voiceprint."
                        )
                    }
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        mode = RecorderMode.IDLE,
                        isEnrolling = false,
                        isVoiceprintEnrolled = true,
                        enrollmentProgress = 0f,
                        enrollmentStatus = "",
                        statusMessage = "Voiceprint enrolled successfully. You can now enable Speaker Lock."
                    )
                }
                engine.nativeSetBypassSpeakerGate(false)
                engine.nativeSetSpeakerLockEnabled(_uiState.value.speakerLockEnabled && true)
            } finally {
                withContext(Dispatchers.IO) {
                    try { if (tempFile.exists()) tempFile.delete() } catch (_: Exception) {}
                }
                // If we were cancelled mid-way, make sure engine is not left running.
                if (!isActive) {
                    withContext(Dispatchers.IO) { try { engine.nativeStop() } catch (_: Exception) {} }
                }
            }
        }
        enrollmentJob = job
    }

    fun cancelEnrollment() {
        if (_uiState.value.mode != RecorderMode.ENROLLING) return
        val job = enrollmentJob
        enrollmentJob = null
        job?.cancel()
        viewModelScope.launch {
            // Give the cancelled job a moment to unwind; then ensure engine is stopped.
            delay(100)
            stopLevelPolling()
            withContext(Dispatchers.IO) {
                try { engine.nativeStop() } catch (_: Exception) {}
            }
            val tempFile = java.io.File(app.cacheDir, "enrollment_temp.wav")
            withContext(Dispatchers.IO) { if (tempFile.exists()) tempFile.delete() }
            engine.nativeSetBypassSpeakerGate(!speakerVerifier.hasEnrolledVoiceprint())
            _uiState.update {
                it.copy(
                    mode = RecorderMode.IDLE,
                    isEnrolling = false,
                    enrollmentProgress = 0f,
                    enrollmentStatus = "",
                    statusMessage = "Enrollment canceled."
                )
            }
        }
    }

    fun deleteVoiceprint() {
        viewModelScope.launch(Dispatchers.IO) {
            speakerVerifier.deleteEnrollment()
            engine.nativeSetBypassSpeakerGate(true)
            engine.nativeSetSpeakerLockEnabled(false)
            _uiState.update {
                it.copy(
                    isVoiceprintEnrolled = false,
                    speakerLockEnabled = false,
                    currentSimilarity = 0f,
                    statusMessage = "Voiceprint deleted."
                )
            }
        }
    }

    private suspend fun startEngine(deviceId: Int, outputPath: String): Boolean {
        return withContext(Dispatchers.IO) {
            // Apply current settings before start.
            engine.nativeSetNoiseSuppressionEnabled(_uiState.value.noiseSuppressionEnabled)
            engine.nativeSetSimilarityThreshold(_uiState.value.similarityThreshold)
            engine.nativeSetTargetSimilarity(0f)
            val enrolled = speakerVerifier.hasEnrolledVoiceprint()
            engine.nativeSetBypassSpeakerGate(!enrolled)
            val speakerLock = _uiState.value.speakerLockEnabled && enrolled
            engine.nativeSetSpeakerLockEnabled(speakerLock)

            val ok = engine.nativeStart(deviceId, outputPath)
            if (!ok) {
                Log.e(TAG, "nativeStart failed: ${engine.nativeGetLastError()}")
            }
            ok
        }
    }

    private fun startTimer() {
        stopTimer()
        timerJob = viewModelScope.launch {
            val start = System.currentTimeMillis()
            while (isActive && _uiState.value.isRecording) {
                _uiState.update { it.copy(elapsedMs = System.currentTimeMillis() - start) }
                delay(200)
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    private fun startLevelPolling() {
        stopLevelPolling()
        levelJob = viewModelScope.launch {
            while (isActive && (_uiState.value.isRecording || _uiState.value.isEnrolling)) {
                val level = engine.nativeGetCurrentLevel()
                val gain = engine.nativeGetCurrentGain()
                val running = engine.nativeIsRunning()
                _uiState.update { it.copy(currentLevel = level, currentGain = gain) }

                if (!running && _uiState.value.mode == RecorderMode.RECORDING) {
                    // Engine stopped unexpectedly (e.g. device error).
                    handleDeviceDisconnected()
                    break
                }
                delay(LEVEL_POLL_MS)
            }
        }
    }

    private fun stopLevelPolling() {
        levelJob?.cancel()
        levelJob = null
    }

    private fun startVerificationLoop() {
        stopVerificationLoop()
        // Only run verification if we have a model and an enrolled voiceprint.
        val shouldRun = _uiState.value.isModelAvailable && _uiState.value.isVoiceprintEnrolled
        if (!shouldRun) {
            engine.nativeSetBypassSpeakerGate(true)
            return
        }
        engine.nativeSetBypassSpeakerGate(false)

        verifyJob = viewModelScope.launch(Dispatchers.Default) {
            val window = FloatArray(VERIFY_WINDOW_SAMPLES)
            var windowFill = 0
            val readChunk = FloatArray(2400) // 50ms

            while (isActive && _uiState.value.isRecording) {
                // If speaker lock is disabled, keep similarity updated slowly but don't force gate.
                val enrolled = speakerVerifier.hasEnrolledVoiceprint()
                if (!enrolled || !_uiState.value.isModelAvailable) {
                    engine.nativeSetBypassSpeakerGate(true)
                    delay(200)
                    continue
                } else {
                    engine.nativeSetBypassSpeakerGate(false)
                }

                var readSomething = false
                while (true) {
                    val n = engine.nativeReadVerificationSamples(readChunk, readChunk.size)
                    if (n <= 0) break
                    readSomething = true
                    // Append into window with overlap handling.
                    var i = 0
                    while (i < n) {
                        val space = VERIFY_WINDOW_SAMPLES - windowFill
                        val toCopy = minOf(space, n - i)
                        System.arraycopy(readChunk, i, window, windowFill, toCopy)
                        windowFill += toCopy
                        i += toCopy
                        if (windowFill >= VERIFY_WINDOW_SAMPLES) {
                            // Evaluate similarity on this 500ms window.
                            val sim = try {
                                speakerVerifier.similarityToEnrolled(window.copyOf(), sampleRateHz = 48000)
                            } catch (e: Exception) {
                                Log.e(TAG, "Similarity computation failed", e)
                                0f
                            }
                            engine.nativeSetTargetSimilarity(sim)
                            _uiState.update { it.copy(currentSimilarity = sim) }

                            // Keep overlap: shift last (WINDOW-HOP) samples to front.
                            val keep = (VERIFY_WINDOW_SAMPLES - VERIFY_HOP_SAMPLES).coerceAtLeast(0)
                            if (keep > 0) {
                                System.arraycopy(window, VERIFY_WINDOW_SAMPLES - keep, window, 0, keep)
                                windowFill = keep
                            } else {
                                windowFill = 0
                            }
                        }
                    }
                }

                if (!readSomething) {
                    delay(30)
                } else {
                    delay(10)
                }
            }
        }
    }

    private fun stopVerificationLoop() {
        verifyJob?.cancel()
        verifyJob = null
        engine.nativeSetTargetSimilarity(0f)
        _uiState.update { it.copy(currentSimilarity = 0f) }
    }

    private fun handleDeviceDisconnected() {
        viewModelScope.launch {
            val wasRecording = _uiState.value.isRecording
            val wasEnrolling = _uiState.value.isEnrolling
            stopTimer()
            stopVerificationLoop()
            stopLevelPolling()
            withContext(Dispatchers.IO) {
                try { engine.nativeStop() } catch (_: Exception) {}
            }
            val msg = when {
                wasRecording -> "USB microphone disconnected. Recording stopped and saved."
                wasEnrolling -> "USB microphone disconnected. Enrollment canceled."
                else -> "USB microphone disconnected."
            }
            currentOutputFile = null
            _uiState.update {
                it.copy(
                    mode = RecorderMode.IDLE,
                    isRecording = false,
                    isEnrolling = false,
                    currentLevel = 0f,
                    currentGain = 1f,
                    currentSimilarity = 0f,
                    errorMessage = msg
                )
            }
            if (wasRecording) refreshRecordings()
        }
    }

    // --- Playback ---

    fun playRecording(item: RecordingItem) {
        viewModelScope.launch {
            val path = item.file.absolutePath
            if (_uiState.value.currentlyPlayingPath == path && _uiState.value.isPlaying) {
                stopPlayback()
                return@launch
            }
            stopPlayback()
            try {
                val player = MediaPlayer()
                player.setDataSource(app, Uri.fromFile(item.file))
                player.setOnCompletionListener {
                    _uiState.update { it.copy(isPlaying = false, currentlyPlayingPath = null) }
                    try { it.release() } catch (_: Exception) {}
                    if (mediaPlayer === it) mediaPlayer = null
                }
                player.setOnErrorListener { mp, _, _ ->
                    _uiState.update { it.copy(isPlaying = false, currentlyPlayingPath = null, errorMessage = "Playback failed.") }
                    try { mp.release() } catch (_: Exception) {}
                    if (mediaPlayer === mp) mediaPlayer = null
                    true
                }
                player.prepare()
                player.start()
                mediaPlayer = player
                _uiState.update { it.copy(currentlyPlayingPath = path, isPlaying = true) }
            } catch (e: Exception) {
                Log.e(TAG, "Playback failed", e)
                _uiState.update { it.copy(errorMessage = "Playback failed: ${e.message}") }
            }
        }
    }

    fun stopPlayback() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Exception) {
        }
        mediaPlayer = null
        _uiState.update { it.copy(isPlaying = false, currentlyPlayingPath = null) }
    }

    fun deleteRecording(item: RecordingItem) {
        viewModelScope.launch(Dispatchers.IO) {
            if (_uiState.value.currentlyPlayingPath == item.file.absolutePath) {
                withContext(Dispatchers.Main) { stopPlayback() }
            }
            recordingsRepo.deleteRecording(item.file)
            refreshRecordings()
        }
    }

    override fun onCleared() {
        super.onCleared()
        try { stopPlayback() } catch (_: Exception) {}
        try { usbTracker.stop() } catch (_: Exception) {}
        try { engine.nativeStop() } catch (_: Exception) {}
        try { engine.nativeDestroy() } catch (_: Exception) {}
        try { speakerVerifier.close() } catch (_: Exception) {}
    }
}
