package com.tkleisas.videotranscriber.core

import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.stt.SileroVadConfig
import java.io.File

/** Output formats offered by the CLI and UI. */
enum class OutputFormat(val id: String, val extension: String, val label: String) {
    PLAIN("plain", "txt", "Plain transcript"),
    TIMESTAMPS("timestamps", "timestamps.txt", "Transcript with timestamps"),
    SRT("srt", "srt", "SRT subtitles"),
    JSON("json", "json", "JSON (segments + words)"),
    ;

    companion object {
        fun parse(value: String): OutputFormat? = when (value.trim().lowercase()) {
            "plain", "txt", "text", "transcript" -> PLAIN
            "timestamps", "timestamped", "timestamps.txt", "ts" -> TIMESTAMPS
            "srt", "subrip", "subtitles" -> SRT
            "json" -> JSON
            else -> null
        }
    }
}

/** A selectable transcription language; a null code means automatic language mode. */
data class LanguageOption(val code: String?, val label: String)

val SUPPORTED_LANGUAGES: List<LanguageOption> = listOf(
    LanguageOption(null, "Auto detect"),
    LanguageOption("en", "English"),
    LanguageOption("el", "Greek"),
    LanguageOption("fr", "French"),
    LanguageOption("de", "German"),
    LanguageOption("it", "Italian"),
    LanguageOption("es", "Spanish"),
    LanguageOption("pt", "Portuguese"),
    LanguageOption("nl", "Dutch"),
    LanguageOption("pl", "Polish"),
    LanguageOption("zh", "Chinese"),
    LanguageOption("ja", "Japanese"),
    LanguageOption("ko", "Korean"),
    LanguageOption("vi", "Vietnamese"),
    LanguageOption("ar", "Arabic"),
)

fun languageLabel(code: String?): String =
    SUPPORTED_LANGUAGES.firstOrNull { it.code.equals(code, ignoreCase = true) }?.label
        ?: code?.let { "Unknown ($it)" }
        ?: "Auto detect"

/** Which VAD backend to use. [AUTO] prefers Silero and falls back to the energy VAD. */
enum class VadBackend(val id: String) {
    AUTO("auto"),
    SILERO("silero"),
    ENERGY("energy"),
    ;

    companion object {
        fun parse(value: String): VadBackend? = entries.firstOrNull { it.id.equals(value.trim(), ignoreCase = true) }
    }
}

data class VadOptions(
    val backend: VadBackend = VadBackend.AUTO,
    val sileroConfig: SileroVadConfig = SileroVadConfig(),
    val energyThresholdRms: Float = 0.012f,
    val energyMinSpeechMs: Int = 250,
    val energyMinSilenceMs: Int = 600,
    val energyPadMs: Int = 150,
    val energyMaxSegmentMs: Int = 30_000,
)

/** Heuristics used to group words into subtitle cues. */
data class CueOptions(
    val maxLineChars: Int = 42,
    val maxLines: Int = 2,
    val maxCueDurationMs: Long = 6_000,
    val minCueDurationMs: Long = 800,
    val pauseSplitMs: Long = 900,
    val minCharsForSentenceSplit: Int = 24,
)

data class TranscriptionOptions(
    /** ISO code such as "en", "el", ... or null for auto. */
    val language: String? = null,
    /** Clean transcript style removes fillers, repetitions and false starts. */
    val clean: Boolean = false,
    val format: OutputFormat = OutputFormat.PLAIN,
    val vad: VadOptions = VadOptions(),
    val cues: CueOptions = CueOptions(),
)

data class TranscribedWord(
    val text: String,
    /** Absolute milliseconds in the source media timeline. */
    val startMs: Long,
    val endMs: Long,
    val segmentIndex: Int = -1,
)

data class TranscribedSegment(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<TranscribedWord>,
)

data class SubtitleCue(
    /** 1-based cue index (matches SRT numbering). */
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    /** Single-line cue text. */
    val text: String,
    /** Cue text wrapped for subtitles (1..maxLines lines). */
    val lines: List<String>,
    val words: List<TranscribedWord>,
)

data class TranscriptionStats(
    val audioSeconds: Double,
    val decodeMs: Long,
    val vadMs: Long,
    val transcribeMs: Long,
    val totalMs: Long,
    val speechSegments: Int,
    val speechSeconds: Double,
    val vadBackend: String,
    val decoder: String,
)

data class TranscriptionResult(
    val sourceName: String,
    val sourceDurationMs: Long,
    val language: String?,
    val requestedLanguage: String?,
    val clean: Boolean,
    val segments: List<TranscribedSegment>,
    val cues: List<SubtitleCue>,
    val plainText: String,
    val stats: TranscriptionStats,
) {
    fun render(format: OutputFormat = OutputFormat.PLAIN): String = Formatters.render(this, format)

    fun suggestedOutputName(format: OutputFormat = OutputFormat.PLAIN): String =
        suggestedOutputName(sourceName, format)
}

data class DecodedMedia(
    val audio: PcmAudio,
    val sourceDurationMs: Long,
    val sourceName: String,
    val decoder: String,
)

enum class Stage(val label: String) {
    DECODING("Decoding media"),
    VAD("Detecting speech"),
    TRANSCRIBING("Transcribing"),
    FORMATTING("Formatting output"),
    DONE("Done"),
}

data class TranscriptionProgress(
    val stage: Stage,
    /** Overall progress from 0 to 1. */
    val fraction: Float,
    val segmentIndex: Int = 0,
    val segmentCount: Int = 0,
    val message: String = "",
)

class ModelNotFoundException(message: String) : Exception(message)

class MediaDecodingException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Builds `<base>.<ext>` from an input file name. */
fun suggestedOutputName(inputName: String, format: OutputFormat): String {
    val name = File(inputName).name
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    return "$base.${format.extension}"
}
