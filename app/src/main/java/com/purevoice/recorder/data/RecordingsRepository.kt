package com.purevoice.recorder.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingsRepository(private val context: Context) {

    private val appContext = context.applicationContext

    fun recordingsDir(): File {
        val dir = appContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: appContext.filesDir
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun createNewRecordingFile(): File {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return File(recordingsDir(), "PureVoice_$ts.wav")
    }

    fun listRecordings(): List<RecordingItem> {
        val dir = recordingsDir()
        val files = dir.listFiles { f -> f.isFile && f.extension.lowercase(Locale.US) == "wav" }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        return files.map { f ->
            RecordingItem(
                file = f,
                name = f.name,
                durationMs = readDurationMs(f),
                sizeBytes = f.length(),
                lastModifiedMs = f.lastModified()
            )
        }
    }

    fun deleteRecording(file: File): Boolean {
        return try {
            if (file.exists()) file.delete() else false
        } catch (_: Exception) {
            false
        }
    }

    private fun readDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            durationStr?.toLongOrNull() ?: estimateDurationFromWav(file)
        } catch (_: Exception) {
            estimateDurationFromWav(file)
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Fallback duration estimate for PCM WAV (16-bit mono).
     */
    private fun estimateDurationFromWav(file: File): Long {
        return try {
            val bytes = file.length()
            val dataBytes = (bytes - 44).coerceAtLeast(0)
            // 16-bit mono @ 48kHz = 96000 bytes/sec
            val seconds = dataBytes.toDouble() / 96000.0
            (seconds * 1000.0).toLong()
        } catch (_: Exception) {
            0L
        }
    }
}
