package com.tkleisas.videotranscriber.core

/** Time-stamp formatting helpers shared by the formatters. */
object TimeFormat {
    /** `HH:MM:SS,mmm` (SubRip). */
    fun srtTime(ms: Long): String {
        val total = ms.coerceAtLeast(0)
        val hours = total / 3_600_000
        val minutes = (total % 3_600_000) / 60_000
        val seconds = (total % 60_000) / 1_000
        val millis = total % 1_000
        return "${two(hours)}:${two(minutes)}:${two(seconds)},${three(millis)}"
    }

    /** `HH:MM:SS.mmm` (timestamped transcript). */
    fun clockTime(ms: Long): String {
        val total = ms.coerceAtLeast(0)
        val hours = total / 3_600_000
        val minutes = (total % 3_600_000) / 60_000
        val seconds = (total % 60_000) / 1_000
        val millis = total % 1_000
        return "${two(hours)}:${two(minutes)}:${two(seconds)}.${three(millis)}"
    }

    /** Short human duration such as `1:02:03` or `2:03`. */
    fun shortDuration(ms: Long): String {
        val total = ms.coerceAtLeast(0) / 1000
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return if (hours > 0) "$hours:${two(minutes)}:${two(seconds)}" else "$minutes:${two(seconds)}"
    }

    private fun two(value: Long): String = if (value < 10) "0$value" else value.toString()
    private fun three(value: Long): String = value.toString().padStart(3, '0')
}

/** Word-joining and line-wrapping helpers aware of Greek/Latin/CJK punctuation. */
object TextLayout {
    private val noSpaceBefore = ",.!?;:%)]}»”’…،؛؟。，、！？；：）」』】》".toSet()
    private val noSpaceAfter = "([{\"'«“‘".toSet()

    internal fun isCjk(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' || c in '\u3040'..'\u30FF' ||
            c in '\uAC00'..'\uD7AF' || c in '\uF900'..'\uFAFF'

    internal fun isCjkPunctuation(c: Char): Boolean =
        c in '\u3000'..'\u303F' || c in '\uFF00'..'\uFFEF'

    /** Joins word tokens with spaces, avoiding spaces before punctuation and between CJK glyphs. */
    fun joinWords(words: List<String>): String {
        val sb = StringBuilder()
        for (raw in words) {
            val word = raw.trim()
            if (word.isEmpty()) continue
            if (sb.isNotEmpty()) {
                val prev = sb[sb.length - 1]
                val next = word[0]
                val prevCjk = isCjk(prev) || isCjkPunctuation(prev)
                val nextCjk = isCjk(next) || isCjkPunctuation(next)
                val attach = next in noSpaceBefore || prev in noSpaceAfter || (prevCjk && nextCjk)
                if (!attach) sb.append(' ')
            }
            sb.append(word)
        }
        return sb.toString()
    }

    /**
     * Wraps [text] into at most [maxLines] lines, splitting at word boundaries
     * and balancing line lengths (SRT uses 2 lines of up to ~42 characters).
     */
    fun wrapLines(text: String, maxLineChars: Int, maxLines: Int): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (maxLines <= 1 || trimmed.length <= maxLineChars) return listOf(trimmed)
        if (maxLines == 2) return wrapTwoLines(trimmed)
        // General greedy wrap used for maxLines > 2.
        val words = trimmed.split(' ')
        val lines = ArrayList<String>()
        var current = StringBuilder()
        for (word in words) {
            if (current.isEmpty()) {
                current.append(word)
            } else if (current.length + 1 + word.length <= maxLineChars) {
                current.append(' ').append(word)
            } else {
                lines += current.toString()
                current = StringBuilder(word)
            }
        }
        if (current.isNotEmpty()) lines += current.toString()
        return lines
    }

    private fun wrapTwoLines(text: String): List<String> {
        var bestIndex = -1
        var bestMax = Int.MAX_VALUE
        var bestDiff = Int.MAX_VALUE
        for (i in text.indices) {
            if (text[i] != ' ') continue
            val left = text.substring(0, i).trimEnd()
            val right = text.substring(i + 1).trimStart()
            if (left.isEmpty() || right.isEmpty()) continue
            val maxLen = maxOf(left.length, right.length)
            val diff = kotlin.math.abs(left.length - right.length)
            if (maxLen < bestMax || (maxLen == bestMax && diff < bestDiff)) {
                bestMax = maxLen
                bestDiff = diff
                bestIndex = i
            }
        }
        if (bestIndex < 0) return listOf(text)
        val left = text.substring(0, bestIndex).trimEnd()
        val right = text.substring(bestIndex + 1).trimStart()
        return listOf(left, right)
    }
}
