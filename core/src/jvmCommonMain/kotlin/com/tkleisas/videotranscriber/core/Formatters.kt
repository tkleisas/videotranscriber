package com.tkleisas.videotranscriber.core

import java.util.Locale

/** Renders a [TranscriptionResult] into plain, timestamped, SRT or JSON text. */
object Formatters {
    fun render(result: TranscriptionResult, format: OutputFormat): String = when (format) {
        OutputFormat.PLAIN -> plainText(result.segments)
        OutputFormat.TIMESTAMPS -> timestamped(result.cues)
        OutputFormat.SRT -> srt(result.cues)
        OutputFormat.JSON -> json(result)
    }

    /** Plain transcript with paragraphs grouped by pauses and length. */
    fun plainText(segments: List<TranscribedSegment>): String {
        if (segments.isEmpty()) return ""
        val paragraphs = ArrayList<String>()
        val current = StringBuilder()
        var lastEnd = Long.MIN_VALUE
        for (segment in segments) {
            val text = segment.text.trim()
            if (text.isEmpty()) continue
            val newParagraph = current.isNotEmpty() &&
                (segment.startMs - lastEnd >= 2_000L || current.length + text.length + 1 > 480)
            if (newParagraph) {
                paragraphs += current.toString()
                current.clear()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(text)
            lastEnd = segment.endMs
        }
        if (current.isNotEmpty()) paragraphs += current.toString()
        if (paragraphs.isEmpty()) return ""
        return paragraphs.joinToString("\n\n") + "\n"
    }

    /** One line per cue: `[HH:MM:SS.mmm --> HH:MM:SS.mmm] text`. */
    fun timestamped(cues: List<SubtitleCue>): String {
        if (cues.isEmpty()) return ""
        return cues.joinToString("\n") { cue ->
            "[${TimeFormat.clockTime(cue.startMs)} --> ${TimeFormat.clockTime(cue.endMs)}] ${cue.text}"
        } + "\n"
    }

    /** Standard SubRip (.srt) output. */
    fun srt(cues: List<SubtitleCue>): String {
        if (cues.isEmpty()) return ""
        val sb = StringBuilder()
        for (cue in cues) {
            sb.append(cue.index).append('\n')
            sb.append(TimeFormat.srtTime(cue.startMs))
                .append(" --> ")
                .append(TimeFormat.srtTime(cue.endMs))
                .append('\n')
            val lines = cue.lines.ifEmpty { listOf(cue.text) }
            for (line in lines) sb.append(line).append('\n')
            sb.append('\n')
        }
        return sb.toString()
    }

    /** Machine-readable JSON with the full text, segments, words, cues and stats. */
    fun json(result: TranscriptionResult): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"source\": ").append(jsonString(result.sourceName)).append(",\n")
        sb.append("  \"durationMs\": ").append(result.sourceDurationMs).append(",\n")
        sb.append("  \"language\": ").append(result.language?.let(::jsonString) ?: "null").append(",\n")
        sb.append("  \"requestedLanguage\": ").append(result.requestedLanguage?.let(::jsonString) ?: "null").append(",\n")
        sb.append("  \"style\": ").append(jsonString(if (result.clean) "clean" else "verbatim")).append(",\n")
        sb.append("  \"text\": ").append(jsonString(result.plainText.trim())).append(",\n")

        sb.append("  \"stats\": {\n")
        sb.append("    \"audioSeconds\": ").append(decimal(result.stats.audioSeconds)).append(",\n")
        sb.append("    \"speechSeconds\": ").append(decimal(result.stats.speechSeconds)).append(",\n")
        sb.append("    \"speechSegments\": ").append(result.stats.speechSegments).append(",\n")
        sb.append("    \"decodeMs\": ").append(result.stats.decodeMs).append(",\n")
        sb.append("    \"vadMs\": ").append(result.stats.vadMs).append(",\n")
        sb.append("    \"transcribeMs\": ").append(result.stats.transcribeMs).append(",\n")
        sb.append("    \"totalMs\": ").append(result.stats.totalMs).append(",\n")
        sb.append("    \"vadBackend\": ").append(jsonString(result.stats.vadBackend)).append(",\n")
        sb.append("    \"decoder\": ").append(jsonString(result.stats.decoder)).append("\n")
        sb.append("  },\n")

        sb.append("  \"segments\": [")
        if (result.segments.isNotEmpty()) {
            sb.append('\n')
            result.segments.forEachIndexed { i, segment ->
                sb.append("    {\n")
                sb.append("      \"index\": ").append(segment.index).append(",\n")
                sb.append("      \"startMs\": ").append(segment.startMs).append(",\n")
                sb.append("      \"endMs\": ").append(segment.endMs).append(",\n")
                sb.append("      \"text\": ").append(jsonString(segment.text)).append(",\n")
                sb.append("      \"words\": [")
                if (segment.words.isNotEmpty()) {
                    sb.append('\n')
                    segment.words.forEachIndexed { wi, word ->
                        sb.append("        {\"text\": ").append(jsonString(word.text))
                            .append(", \"startMs\": ").append(word.startMs)
                            .append(", \"endMs\": ").append(word.endMs).append('}')
                        if (wi < segment.words.size - 1) sb.append(',')
                        sb.append('\n')
                    }
                    sb.append("      ]")
                } else {
                    sb.append(']')
                }
                sb.append("\n    }")
                if (i < result.segments.size - 1) sb.append(',')
                sb.append('\n')
            }
            sb.append("  ],\n")
        } else {
            sb.append("],\n")
        }

        sb.append("  \"cues\": [")
        if (result.cues.isNotEmpty()) {
            sb.append('\n')
            result.cues.forEachIndexed { i, cue ->
                sb.append("    {\n")
                sb.append("      \"index\": ").append(cue.index).append(",\n")
                sb.append("      \"startMs\": ").append(cue.startMs).append(",\n")
                sb.append("      \"endMs\": ").append(cue.endMs).append(",\n")
                sb.append("      \"text\": ").append(jsonString(cue.text)).append(",\n")
                sb.append("      \"lines\": [")
                sb.append(cue.lines.joinToString(", ") { jsonString(it) })
                sb.append("]\n")
                sb.append("    }")
                if (i < result.cues.size - 1) sb.append(',')
                sb.append('\n')
            }
            sb.append("  ]\n")
        } else {
            sb.append("]\n")
        }

        sb.append("}\n")
        return sb.toString()
    }

    internal fun jsonString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch < ' ') {
                    sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun decimal(value: Double): String =
        if (value.isNaN() || value.isInfinite()) "0.0" else String.format(Locale.ROOT, "%.3f", value)
}
