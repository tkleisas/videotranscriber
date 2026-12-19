package com.tkleisas.athina.speech.stt

import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.SpeechSpan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Settings for the Silero VAD segmenter (durations in milliseconds). */
data class SileroVadConfig(
    /** Speech probability at or above which a frame starts speech. */
    val threshold: Double = 0.5,
    /** Segments shorter than this are dropped. */
    val minSpeechMs: Int = 250,
    /** Silence long enough to end the current speech segment. */
    val minSilenceMs: Int = 600,
    /** Padding kept before and after each speech segment. */
    val padMs: Int = 150,
    /** Longer segments are split at the longest pause when possible (0 = no limit). */
    val maxSpeechMs: Int = 30_000,
)

/**
 * Silero VAD v6.2 backed by transcribe.cpp's VAD role through the same JNI
 * library as [CohereSpeechRecognizer]. Accepts any PCM rate (resamples to
 * 16 kHz mono internally) and returns speech spans in 16 kHz sample coordinates.
 */
class SileroVad(modelPath: String) : AutoCloseable {
    private val modelFile = File(modelPath)
    private val handle: Long
    private val mutex = Mutex()
    @Volatile
    private var closed = false

    init {
        require(modelFile.isFile) { "Silero VAD GGUF model not found: $modelPath" }
        CohereLibrary.ensureLoaded()
        handle = CohereJni.nativeVadLoad(modelFile.absolutePath)
        check(handle != 0L) { "Failed to load Silero VAD model: $modelPath" }
    }

    suspend fun segment(audio: PcmAudio, config: SileroVadConfig = SileroVadConfig()): List<SpeechSpan> {
        check(!closed) { "VAD is closed" }
        if (audio.samples.isEmpty()) return emptyList()
        val prepared = audio.mono().resample(TARGET_SAMPLE_RATE)
        if (prepared.samples.isEmpty()) return emptyList()
        val raw = mutex.withLock {
            withContext(Dispatchers.Default) {
                CohereJni.nativeVadRun(
                    handle,
                    prepared.samples,
                    config.threshold,
                    config.minSpeechMs,
                    config.minSilenceMs,
                    config.padMs,
                    config.maxSpeechMs,
                )
            }
        } ?: DoubleArray(0)
        val total = prepared.samples.size
        return buildList(raw.size / 2) {
            for (i in 0 until raw.size / 2) {
                val start = raw[i * 2].toInt().coerceIn(0, total)
                val end = raw[i * 2 + 1].toInt().coerceIn(0, total)
                if (end > start) add(SpeechSpan(start, end, TARGET_SAMPLE_RATE))
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { CohereJni.nativeVadUnload(handle) }
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 16_000
    }
}
