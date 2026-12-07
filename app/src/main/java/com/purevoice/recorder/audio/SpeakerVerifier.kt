package com.purevoice.recorder.audio

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Speaker embedding extraction and verification using an ONNX model bundled in assets.
 *
 * The model is expected to take a mono waveform (float32) and produce a fixed-size embedding.
 * Common layouts supported:
 *  - input [1, N] or [N] or [1, 1, N]
 *  - output [1, D] or [D]
 *
 * For best results use a 16 kHz speaker-embedding model (e.g. ECAPA/Wespeaker export) named
 * speaker_embedding.onnx in app/src/main/assets/.
 */
class SpeakerVerifier(private val context: Context) {

    companion object {
        private const val TAG = "SpeakerVerifier"
        private const val MODEL_ASSET_NAME = "speaker_embedding.onnx"
        private const val EMBEDDING_FILE_NAME = "voiceprint_embedding.json"
        private const val TARGET_SAMPLE_RATE = 16000
        private const val MIN_ENROLL_SECONDS = 3.0f
    }

    private val appContext = context.applicationContext
    private val ortEnv: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val lock = Any()

    @Volatile
    private var session: OrtSession? = null

    @Volatile
    private var inputName: String? = null

    @Volatile
    private var inputRank: Int = 2

    @Volatile
    private var expectedSampleRate: Int = TARGET_SAMPLE_RATE

    fun isModelAvailable(): Boolean {
        return try {
            appContext.assets.open(MODEL_ASSET_NAME).close()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun hasEnrolledVoiceprint(): Boolean = getEmbeddingFile().exists()

    fun getEnrolledEmbedding(): FloatArray? {
        val file = getEmbeddingFile()
        if (!file.exists()) return null
        return try {
            val json = JSONObject(file.readText())
            val arr = json.optJSONArray("embedding") ?: return null
            FloatArray(arr.length()) { i -> arr.getDouble(i).toFloat() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read enrolled embedding", e)
            null
        }
    }

    fun deleteEnrollment() {
        val f = getEmbeddingFile()
        if (f.exists()) f.delete()
    }

    @Synchronized
    fun close() {
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
    }

    /**
     * Extracts a normalized speaker embedding from 48kHz mono audio.
     * Returns null if the model is missing or inference fails.
     */
    fun extractEmbedding(samples48k: FloatArray, sampleRateHz: Int = 48000): FloatArray? {
        if (samples48k.isEmpty()) return null
        val minSamples = (sampleRateHz * MIN_ENROLL_SECONDS).toInt()
        if (samples48k.size < minSamples) {
            Log.w(TAG, "Not enough audio for embedding: ${samples48k.size} samples")
            return null
        }

        synchronized(lock) {
            val sess = ensureSession() ?: return null
            val name = inputName ?: return null
            val rank = inputRank

            return try {
                // Resample to target rate for the model (most speaker models expect 16kHz).
                val audio16k = resampleLinear(samples48k, sampleRateHz, expectedSampleRate)
                val trimmed = trimOrPad(audio16k, expectedSampleRate, maxSeconds = 10)
                val normalized = normalizeAudio(trimmed)

                val shape: LongArray
                val tensor: OnnxTensor = when (rank) {
                    1 -> {
                        shape = longArrayOf(normalized.size.toLong())
                        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(normalized), shape)
                    }
                    3 -> {
                        shape = longArrayOf(1, 1, normalized.size.toLong())
                        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(normalized), shape)
                    }
                    else -> { // rank 2 default
                        shape = longArrayOf(1, normalized.size.toLong())
                        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(normalized), shape)
                    }
                }

                tensor.use { t ->
                    sess.run(mapOf(name to t)).use { results ->
                        val value = results[0].value
                        val embedding = toFloatVector(value) ?: return null
                        l2Normalize(embedding)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Embedding extraction failed", e)
                // Try one fallback: if rank guess was wrong, swap between 2 and 3.
                tryFallbackInference(sess, name, rank, samples48k, sampleRateHz)
            }
        }
    }

    private fun tryFallbackInference(
        sess: OrtSession,
        name: String,
        triedRank: Int,
        samples48k: FloatArray,
        sampleRateHz: Int
    ): FloatArray? {
        val fallbackRank = when (triedRank) {
            2 -> 3
            3 -> 2
            else -> 2
        }
        return try {
            val audio16k = resampleLinear(samples48k, sampleRateHz, expectedSampleRate)
            val trimmed = trimOrPad(audio16k, expectedSampleRate, maxSeconds = 10)
            val normalized = normalizeAudio(trimmed)
            val tensor = when (fallbackRank) {
                3 -> OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(normalized),
                    longArrayOf(1, 1, normalized.size.toLong())
                )
                else -> OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(normalized),
                    longArrayOf(1, normalized.size.toLong())
                )
            }
            tensor.use { t ->
                sess.run(mapOf(name to t)).use { results ->
                    val embedding = toFloatVector(results[0].value) ?: return null
                    inputRank = fallbackRank // remember working rank
                    l2Normalize(embedding)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Fallback embedding extraction also failed", e)
            null
        }
    }

    fun saveEnrollment(embedding: FloatArray): Boolean {
        return try {
            val json = JSONObject()
            val arr = JSONArray()
            embedding.forEach { arr.put(it.toDouble()) }
            json.put("version", 1)
            json.put("sampleRate", expectedSampleRate)
            json.put("dim", embedding.size)
            json.put("embedding", arr)
            getEmbeddingFile().writeText(json.toString())
            Log.i(TAG, "Saved voiceprint embedding dim=${embedding.size}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save embedding", e)
            false
        }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0f
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        if (denom <= 1e-9f) return 0f
        return (dot / denom).coerceIn(-1f, 1f)
    }

    /**
     * Returns similarity in [0,1] (negative cosine clamped to 0).
     */
    fun similarityToEnrolled(samples48k: FloatArray, sampleRateHz: Int = 48000): Float {
        val enrolled = getEnrolledEmbedding() ?: return 0f
        val emb = extractEmbedding(samples48k, sampleRateHz) ?: return 0f
        if (emb.size != enrolled.size) {
            Log.w(TAG, "Embedding size mismatch: enrolled=${enrolled.size} current=${emb.size}")
            return 0f
        }
        val cos = cosineSimilarity(enrolled, emb)
        // Map [-1,1] to [0,1] conservatively; most same-speaker scores are > 0.2
        return ((cos + 1f) / 2f).coerceIn(0f, 1f)
    }

    private fun ensureSession(): OrtSession? {
        session?.let { return it }
        if (!isModelAvailable()) {
            Log.w(TAG, "Speaker model not found in assets: $MODEL_ASSET_NAME")
            return null
        }
        return try {
            val modelBytes = appContext.assets.open(MODEL_ASSET_NAME).use { it.readBytes() }
            val opts = OrtSession.SessionOptions()
            opts.setIntraOpNumThreads(2)
            val s = ortEnv.createSession(modelBytes, opts)
            session = s

            // Inspect input metadata to choose rank and name.
            val inputEntry = s.inputInfo.entries.firstOrNull()
            if (inputEntry != null) {
                inputName = inputEntry.key
                val info = inputEntry.value.info
                if (info is TensorInfo) {
                    val shape = info.shape
                    inputRank = shape.size
                    // Heuristic: if model name or shape hints at 16k, keep 16k. Otherwise 16k is safe default.
                    expectedSampleRate = TARGET_SAMPLE_RATE
                    Log.i(TAG, "Model input '${inputEntry.key}' shape=${shape.contentToString()} type=${info.type} rank=$inputRank")
                } else {
                    inputName = inputEntry.key
                    inputRank = 2
                }
            } else {
                inputName = "input"
                inputRank = 2
            }
            Log.i(TAG, "ONNX speaker model loaded")
            s
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load ONNX model", e)
            null
        }
    }

    private fun toFloatVector(value: Any?): FloatArray? {
        return when (value) {
            is FloatArray -> value
            is Array<*> -> flattenToFloatArray(value)
            else -> {
                Log.w(TAG, "Unsupported ONNX output type: ${value?.javaClass?.name}")
                null
            }
        }
    }

    private fun flattenToFloatArray(arr: Array<*>): FloatArray? {
        if (arr.isEmpty()) return FloatArray(0)
        val first = arr[0]
        return when (first) {
            is FloatArray -> {
                // Array<FloatArray> -> take first row (batch=1) or flatten
                if (arr.size == 1) {
                    first
                } else {
                    val total = arr.sumOf { (it as? FloatArray)?.size ?: 0 }
                    val out = FloatArray(total)
                    var pos = 0
                    for (row in arr) {
                        val fa = row as? FloatArray ?: continue
                        fa.copyInto(out, pos)
                        pos += fa.size
                    }
                    out
                }
            }
            is Array<*> -> {
                // Nested arrays (e.g. [1][D])
                val flat = ArrayList<Float>()
                fun walk(x: Any?) {
                    when (x) {
                        is FloatArray -> for (v in x) flat.add(v)
                        is Array<*> -> for (v in x) walk(v)
                        is Float -> flat.add(x)
                    }
                }
                walk(arr)
                flat.toFloatArray()
            }
            is Float -> {
                FloatArray(arr.size) { i -> (arr[i] as? Float) ?: 0f }
            }
            else -> {
                Log.w(TAG, "Unexpected nested output type: ${first?.javaClass?.name}")
                null
            }
        }
    }

    private fun l2Normalize(v: FloatArray): FloatArray {
        var sum = 0f
        for (x in v) sum += x * x
        val norm = sqrt(sum)
        if (norm <= 1e-9f) return v
        for (i in v.indices) v[i] /= norm
        return v
    }

    private fun normalizeAudio(samples: FloatArray): FloatArray {
        if (samples.isEmpty()) return samples
        var maxAbs = 0f
        for (s in samples) {
            val a = kotlin.math.abs(s)
            if (a > maxAbs) maxAbs = a
        }
        if (maxAbs < 1e-6f) return samples.copyOf()
        // Scale to ~0.95 peak to be safe.
        val scale = 0.95f / maxAbs
        if (scale >= 1.5f) {
            // Very quiet; apply gain but cap.
            val g = min(scale, 5f)
            return FloatArray(samples.size) { i -> (samples[i] * g).coerceIn(-1f, 1f) }
        }
        return samples.copyOf()
    }

    private fun trimOrPad(samples: FloatArray, sampleRate: Int, maxSeconds: Int): FloatArray {
        val maxSamples = sampleRate * maxSeconds
        if (samples.size <= maxSamples) return samples
        // Take the middle segment (usually most stable speech).
        val start = (samples.size - maxSamples) / 2
        return samples.copyOfRange(start, start + maxSamples)
    }

    /**
     * Linear resampler. Good enough for speaker embedding verification.
     */
    private fun resampleLinear(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input.copyOf()
        if (fromRate <= 0 || toRate <= 0) return input.copyOf()
        val ratio = toRate.toDouble() / fromRate.toDouble()
        val outSize = max(1, (input.size * ratio).toInt())
        val out = FloatArray(outSize)
        for (i in 0 until outSize) {
            val srcPos = i / ratio
            val idx = srcPos.toInt()
            val frac = (srcPos - idx).toFloat()
            val s0 = input[idx.coerceIn(0, input.lastIndex)]
            val s1 = input[(idx + 1).coerceIn(0, input.lastIndex)]
            out[i] = s0 + (s1 - s0) * frac
        }
        return out
    }

    private fun getEmbeddingFile(): File {
        val dir = File(appContext.filesDir, "voiceprint")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, EMBEDDING_FILE_NAME)
    }
}
