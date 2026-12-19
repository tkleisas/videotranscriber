package com.tkleisas.videotranscriber.core

import com.tkleisas.athina.speech.stt.CohereSpeechRecognizer
import com.tkleisas.athina.speech.stt.SileroVad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * High-level transcription engine that owns the loaded models and reuses them
 * across calls. Loads the Cohere model lazily on the first transcription and
 * keeps it resident until [close]. Safe to call from coroutines; calls are
 * serialized because the native model session is single-threaded.
 */
class VideoTranscriberEngine(
    private val cohereModelFile: File,
    private val sileroModelFile: File? = null,
    private val threads: Int? = null,
    private val decoder: MediaDecoder,
) : AutoCloseable {
    private val modelMutex = Mutex()
    private var recognizer: CohereSpeechRecognizer? = null
    private var sileroVad: SileroVad? = null
    private var sileroLoadFailed = false
    @Volatile
    private var closed = false

    val hasSileroModel: Boolean
        get() = !sileroLoadFailed && sileroModelFile?.isFile == true

    init {
        require(cohereModelFile.isFile) { "Cohere GGUF model not found: ${cohereModelFile.path}" }
    }

    suspend fun transcribe(
        file: File,
        options: TranscriptionOptions = TranscriptionOptions(),
        onProgress: (TranscriptionProgress) -> Unit = {},
    ): TranscriptionResult {
        check(!closed) { "Engine is closed" }
        return modelMutex.withLock {
            check(!closed) { "Engine is closed" }
            val recognizer = ensureRecognizer()
            val segmenter = resolveSegmenter(options.vad)
            TranscriptionPipeline(recognizer, segmenter, decoder).transcribe(file, options, onProgress)
        }
    }

    /** Loads the models ahead of the first transcription (optional). */
    suspend fun prepare() {
        check(!closed) { "Engine is closed" }
        modelMutex.withLock {
            ensureRecognizer()
            ensureSilero(optional = true)
        }
    }

    private suspend fun ensureRecognizer(): CohereSpeechRecognizer {
        recognizer?.let { return it }
        return withContext(Dispatchers.Default) {
            recognizer ?: CohereSpeechRecognizer(
                cohereModelFile.absolutePath,
                threads ?: CohereSpeechRecognizer.defaultThreads(),
            ).also { recognizer = it }
        }
    }

    private suspend fun ensureSilero(optional: Boolean): SileroVad? {
        sileroVad?.let { return it }
        if (sileroLoadFailed) return null
        val file = sileroModelFile ?: return null
        if (!file.isFile) return null
        return withContext(Dispatchers.Default) {
            try {
                SileroVad(file.absolutePath).also { sileroVad = it }
            } catch (t: Throwable) {
                sileroLoadFailed = true
                if (optional) {
                    null
                } else {
                    throw IllegalStateException("Could not load Silero VAD model ${file.path}: ${t.message}", t)
                }
            }
        }
    }

    private suspend fun resolveSegmenter(vad: VadOptions): SpeechSegmenter = when (vad.backend) {
        VadBackend.ENERGY -> energySegmenter(vad)
        VadBackend.SILERO -> {
            val model = sileroModelFile
            if (model == null || !model.isFile) {
                throw ModelNotFoundException(
                    "Silero VAD model (${ModelLocator.SILERO_VAD_NAME}) was not found. " +
                        "Place it in a models directory, pass --vad-model PATH, or use --vad energy.",
                )
            }
            val loaded = ensureSilero(optional = false)
                ?: throw IllegalStateException("Silero VAD model could not be loaded: ${model.path}")
            SileroVadSegmenter(loaded, vad.sileroConfig)
        }
        VadBackend.AUTO -> {
            val loaded = ensureSilero(optional = true)
            if (loaded != null) SileroVadSegmenter(loaded, vad.sileroConfig) else energySegmenter(vad)
        }
    }

    private fun energySegmenter(vad: VadOptions): SpeechSegmenter = EnergyVadSegmenter(
        thresholdRms = vad.energyThresholdRms,
        minSpeechMs = vad.energyMinSpeechMs,
        minSilenceMs = vad.energyMinSilenceMs,
        padMs = vad.energyPadMs,
        maxSegmentMs = vad.energyMaxSegmentMs,
    )

    override fun close() {
        if (closed) return
        closed = true
        runCatching { recognizer?.close() }
        runCatching { sileroVad?.close() }
        recognizer = null
        sileroVad = null
    }
}
