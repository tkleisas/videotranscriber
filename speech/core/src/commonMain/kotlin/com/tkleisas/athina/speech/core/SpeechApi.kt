package com.tkleisas.athina.speech.core

import kotlinx.coroutines.flow.Flow

/** Result of one speech recognition request. */
data class Transcript(
    val text: String,
    val language: String,
    val audioSeconds: Double,
    val processingMs: Long,
)

data class TranscribeOptions(
    /** "en", "el", ... or null to let the engine auto-detect. */
    val language: String? = null,
    /** Engine-specific clean transcript mode (Cohere). */
    val clean: Boolean = false,
)

/**
 * Engine-agnostic batch speech recognizer. Implementations are safe to call
 * from coroutines on a background dispatcher and must accept any PCM rate
 * (they resample internally to the rate their model needs).
 */
interface SpeechRecognizer : AutoCloseable {
    val languages: List<String>
    suspend fun transcribe(audio: PcmAudio, options: TranscribeOptions = TranscribeOptions()): Transcript
}

/** Granularity of the timestamps requested from / returned by a recognizer. */
enum class TimestampKind(val code: Int) {
    NONE(0),
    AUTO(1),
    SEGMENT(2),
    WORD(3),
    TOKEN(4),
    ;

    companion object {
        fun fromCode(code: Int): TimestampKind = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/** One timed word relative to the start of the audio that was transcribed. */
data class TimedWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val segmentIndex: Int = -1,
)

/** One timed segment relative to the start of the audio that was transcribed. */
data class TimedSegment(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val speakerId: Int = 0,
    val firstWord: Int = 0,
    val nWords: Int = 0,
)

/** Result of a transcription request that also carries segment/word timing. */
data class DetailedTranscript(
    val text: String,
    val detectedLanguage: String?,
    val segments: List<TimedSegment>,
    val words: List<TimedWord>,
    val returnedTimestampKind: TimestampKind = TimestampKind.NONE,
    val audioSeconds: Double = 0.0,
    val processingMs: Long = 0L,
)

/**
 * Recognizer that can additionally return timed segments and words.
 * Word timestamps are relative to the start of the supplied audio.
 */
interface DetailedSpeechRecognizer : AutoCloseable {
    suspend fun transcribeDetailed(
        audio: PcmAudio,
        options: TranscribeOptions = TranscribeOptions(),
        timestamps: TimestampKind = TimestampKind.WORD,
    ): DetailedTranscript
}

/** Speech span in sample coordinates (referring to a 16 kHz mono timeline by default). */
data class SpeechSpan(
    val startSample: Int,
    val endSample: Int,
    val sampleRateHz: Int = 16_000,
) {
    val startMs: Long get() = startSample * 1000L / sampleRateHz
    val endMs: Long get() = endSample * 1000L / sampleRateHz
    val durationMs: Long get() = (endSample - startSample) * 1000L / sampleRateHz
}

/** A presenter voice offered by a speech synthesizer. */
data class VoiceInfo(val id: String, val gender: String = "unknown")

data class TtsRequest(
    val text: String,
    val language: String = "en",
    val voice: String,
    val speed: Float = 1.0f,
    val maxChunkChars: Int = 300,
)

/**
 * Engine-agnostic text-to-speech synthesizer. Output is mono PCM at [sampleRateHz]
 * (Supertonic: 44.1 kHz). [stream] emits audio chunk by chunk for long text.
 */
interface SpeechSynthesizer : AutoCloseable {
    val voices: List<VoiceInfo>
    val sampleRateHz: Int
    suspend fun synthesize(request: TtsRequest): PcmAudio
    fun stream(request: TtsRequest): Flow<PcmAudio>
}

/** Language helpers shared by apps and IVR flows. */
object SpeechLanguages {
    fun isGreek(text: String): Boolean =
        text.any { it in '\u0370'..'\u03FF' || it in '\u1F00'..'\u1FFF' }

    /** Picks "el" when the text contains Greek letters, otherwise "en". */
    fun detect(text: String): String = if (isGreek(text)) "el" else "en"
}
