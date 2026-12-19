package com.tkleisas.athina.speech.stt

import com.tkleisas.athina.speech.core.DetailedSpeechRecognizer
import com.tkleisas.athina.speech.core.DetailedTranscript
import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.SpeechLanguages
import com.tkleisas.athina.speech.core.SpeechRecognizer
import com.tkleisas.athina.speech.core.TimedSegment
import com.tkleisas.athina.speech.core.TimedWord
import com.tkleisas.athina.speech.core.TimestampKind
import com.tkleisas.athina.speech.core.Transcript
import com.tkleisas.athina.speech.core.TranscribeOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.TimeSource

/** JNI declarations implemented by speech/stt/native/cohere_jni.cpp. Class name is part of the ABI. */
internal object CohereJni {
    external fun nativeLoad(modelPath: String, threads: Int): Long
    external fun nativeTranscribe(handle: Long, pcm: FloatArray, language: String?, clean: Boolean): String
    external fun nativeTranscribeDetailed(
        handle: Long,
        pcm: FloatArray,
        language: String?,
        clean: Boolean,
        timestamps: Int,
    ): Array<Any?>?
    external fun nativeUnload(handle: Long)
    external fun nativeVersion(): String

    external fun nativeVadLoad(modelPath: String): Long
    external fun nativeVadRun(
        handle: Long,
        pcm: FloatArray,
        threshold: Double,
        minSpeechMs: Int,
        minSilenceMs: Int,
        padMs: Int,
        maxSpeechMs: Int,
    ): DoubleArray?
    external fun nativeVadUnload(handle: Long)
}

/** Loads the cohere_jni native library on Android (System.loadLibrary) or desktop (bundled resource). */
internal object CohereLibrary {
    private val loaded: Unit by lazy { load() }

    fun ensureLoaded() {
        loaded
    }

    private fun load() {
        val explicit = System.getProperty("cohere.jni.lib") ?: System.getenv("COHERE_JNI_LIB")
        if (!explicit.isNullOrBlank()) {
            val file = File(explicit)
            if (file.isFile) {
                System.load(file.absolutePath)
                return
            }
        }
        try {
            System.loadLibrary("cohere_jni")
            return
        } catch (_: UnsatisfiedLinkError) {
            // Fall through to the copy bundled in this library's JVM resources.
        }
        val resourcePath = bundledResourcePath()
        val stream = CohereLibrary::class.java.getResourceAsStream(resourcePath)
            ?: error(
                "Native library not found ($resourcePath). " +
                    "Build it with speech/stt/scripts/build-native.sh (or build-native.ps1 on Windows).",
            )
        val suffix = if (resourcePath.endsWith(".dll")) ".dll" else if (resourcePath.endsWith(".dylib")) ".dylib" else ".so"
        val extracted = stream.use { input ->
            val temp = File.createTempFile("cohere_jni-", suffix)
            temp.deleteOnExit()
            temp.outputStream().use { output -> input.copyTo(output) }
            temp.setExecutable(true)
            temp
        }
        System.load(extracted.absolutePath)
    }

    internal fun bundledResourcePath(
        osName: String = System.getProperty("os.name").orEmpty(),
        osArch: String = System.getProperty("os.arch").orEmpty(),
    ): String {
        val os = osName.lowercase()
        val arch = osArch.lowercase()
        val archName = if (arch.contains("aarch64") || arch.contains("arm64")) "arm64" else "x64"
        return when {
            os.contains("win") -> "/native/windows-$archName/cohere_jni.dll"
            os.contains("mac") -> "/native/macos-$archName/libcohere_jni.dylib"
            else -> "/native/linux-$archName/libcohere_jni.so"
        }
    }
}

/**
 * Cohere Transcribe 2 Nano speech recognizer (English, Greek and 12 more languages)
 * backed by transcribe.cpp through JNI. Construction loads the GGUF model, so
 * create instances on a background thread. [transcribe] and [transcribeDetailed]
 * resample any input to 16 kHz mono automatically.
 */
class CohereSpeechRecognizer(
    modelPath: String,
    threads: Int = defaultThreads(),
) : SpeechRecognizer, DetailedSpeechRecognizer {
    private val modelFile = File(modelPath)
    private val handle: Long
    private val mutex = Mutex()
    @Volatile
    private var closed = false

    override val languages: List<String> = SUPPORTED_LANGUAGES

    init {
        require(modelFile.isFile) { "Cohere GGUF model not found: $modelPath" }
        CohereLibrary.ensureLoaded()
        handle = CohereJni.nativeLoad(modelFile.absolutePath, threads.coerceAtLeast(1))
        check(handle != 0L) { "Cohere failed to load model: $modelPath" }
    }

    override suspend fun transcribe(audio: PcmAudio, options: TranscribeOptions): Transcript {
        check(!closed) { "Speech recognizer is closed" }
        require(audio.samples.isNotEmpty()) { "Audio is empty" }
        val prepared = audio.mono().resample(TARGET_SAMPLE_RATE)
        require(prepared.samples.isNotEmpty()) { "Audio is empty after resampling" }
        val mark = TimeSource.Monotonic.markNow()
        val text = mutex.withLock {
            withContext(Dispatchers.Default) {
                CohereJni.nativeTranscribe(handle, prepared.samples, options.language, options.clean)
            }
        }.trim()
        val elapsedMs = mark.elapsedNow().inWholeMilliseconds.coerceAtLeast(1L)
        val language = if (text.isEmpty()) (options.language ?: "en") else SpeechLanguages.detect(text)
        return Transcript(
            text = text,
            language = language,
            audioSeconds = prepared.durationSeconds,
            processingMs = elapsedMs,
        )
    }

    override suspend fun transcribeDetailed(
        audio: PcmAudio,
        options: TranscribeOptions,
        timestamps: TimestampKind,
    ): DetailedTranscript {
        check(!closed) { "Speech recognizer is closed" }
        require(audio.samples.isNotEmpty()) { "Audio is empty" }
        val prepared = audio.mono().resample(TARGET_SAMPLE_RATE)
        require(prepared.samples.isNotEmpty()) { "Audio is empty after resampling" }
        val mark = TimeSource.Monotonic.markNow()
        val raw = mutex.withLock {
            withContext(Dispatchers.Default) {
                CohereJni.nativeTranscribeDetailed(
                    handle,
                    prepared.samples,
                    options.language,
                    options.clean,
                    timestamps.code,
                )
            }
        } ?: error("Native transcription returned no result")
        val elapsedMs = mark.elapsedNow().inWholeMilliseconds.coerceAtLeast(1L)
        return parseDetailed(raw, prepared.durationSeconds, elapsedMs)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { CohereJni.nativeUnload(handle) }
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 16_000

        /** Languages advertised by Cohere Transcribe 2 Nano. */
        val SUPPORTED_LANGUAGES: List<String> = listOf(
            "en", "el", "fr", "de", "it", "es", "pt", "nl", "pl", "zh", "ja", "ko", "vi", "ar",
        )

        fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        fun nativeVersion(): String {
            CohereLibrary.ensureLoaded()
            return CohereJni.nativeVersion()
        }

        internal fun parseDetailed(raw: Array<Any?>, audioSeconds: Double, processingMs: Long): DetailedTranscript {
            val text = (raw.getOrNull(0) as? String).orEmpty().trim()
            val detected = (raw.getOrNull(1) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val segmentMeta = raw.getOrNull(2) as? DoubleArray ?: DoubleArray(0)
            val segmentTexts = raw.getOrNull(3) as? Array<*> ?: emptyArray<Any?>()
            val wordMeta = raw.getOrNull(4) as? DoubleArray ?: DoubleArray(0)
            val wordTexts = raw.getOrNull(5) as? Array<*> ?: emptyArray<Any?>()
            val meta = raw.getOrNull(6) as? DoubleArray ?: DoubleArray(0)

            val segments = ArrayList<TimedSegment>(segmentTexts.size)
            for (i in segmentTexts.indices) {
                val base = i * 5
                if (base + 4 >= segmentMeta.size) break
                segments += TimedSegment(
                    text = (segmentTexts[i] as? String).orEmpty().trim(),
                    startMs = segmentMeta[base].toLong(),
                    endMs = segmentMeta[base + 1].toLong(),
                    speakerId = segmentMeta[base + 4].toInt(),
                    firstWord = segmentMeta[base + 2].toInt(),
                    nWords = segmentMeta[base + 3].toInt(),
                )
            }
            val words = ArrayList<TimedWord>(wordTexts.size)
            for (i in wordTexts.indices) {
                val base = i * 3
                if (base + 2 >= wordMeta.size) break
                val wordText = (wordTexts[i] as? String).orEmpty().trim()
                if (wordText.isEmpty()) continue
                words += TimedWord(
                    text = wordText,
                    startMs = wordMeta[base].toLong(),
                    endMs = wordMeta[base + 1].toLong(),
                    segmentIndex = wordMeta[base + 2].toInt(),
                )
            }
            val returned = TimestampKind.fromCode(meta.getOrNull(0)?.toInt() ?: 0)
            return DetailedTranscript(
                text = text,
                detectedLanguage = detected,
                segments = segments,
                words = words,
                returnedTimestampKind = returned,
                audioSeconds = audioSeconds,
                processingMs = processingMs,
            )
        }
    }
}
