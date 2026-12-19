package com.tkleisas.videotranscriber.core

/**
 * Groups timed words (absolute milliseconds) into subtitle cues.
 *
 * 1. Words are split into sentence/pause units at long pauses and at
 *    sentence-ending punctuation once the unit is reasonably long.
 * 2. Units that exceed the character or duration budget are split into
 *    balanced cues with a small dynamic-programming partitioner that prefers
 *    punctuation boundaries and avoids tiny trailing cues.
 * 3. Very short units (e.g. "Yes.") are merged with the next unit when the
 *    combined cue still fits.
 * 4. Cue timings are adjusted for a minimum duration without overlapping.
 */
object CueBuilder {
    private val strongEndings = ".!?;…。！？；؟؛\u037E".toSet()
    private val softEndings = ",·:，、：—".toSet()
    private val trailingClosers = "\"'”’»)]}".toSet()

    fun build(
        segments: List<TranscribedSegment>,
        audioDurationMs: Long,
        options: CueOptions = CueOptions(),
    ): List<SubtitleCue> {
        val words = segments
            .flatMap { it.words }
            .map { it.copy(text = it.text.trim()) }
            .filter { it.text.isNotEmpty() }
        if (words.isEmpty()) return emptyList()

        val maxChars = (options.maxLineChars * options.maxLines).coerceAtLeast(1)

        // 1. Sentence / pause units.
        val units = ArrayList<MutableList<TranscribedWord>>()
        var unit = ArrayList<TranscribedWord>()
        fun flushUnit() {
            if (unit.isNotEmpty()) {
                units += unit
                unit = ArrayList()
            }
        }
        for (word in words) {
            if (unit.isNotEmpty()) {
                val gap = word.startMs - unit.last().endMs
                if (gap >= options.pauseSplitMs) flushUnit()
            }
            unit.add(word)
            val text = TextLayout.joinWords(unit.map { it.text })
            val duration = maxOf(word.endMs, unit.first().startMs) - unit.first().startMs
            val strong = endsWith(word.text, strongEndings)
            if (strong && (text.length >= options.minCharsForSentenceSplit || duration >= 1_500L)) {
                flushUnit()
            } else if (unit.size > 200 || duration >= options.maxCueDurationMs * 4 || text.length >= maxChars * 4) {
                // Bound the size of a single unit for the balanced splitter.
                flushUnit()
            }
        }
        flushUnit()

        // 2. Split oversized units into balanced cues.
        val pieces = ArrayList<List<TranscribedWord>>()
        for (u in units) pieces += splitBalanced(u, options, maxChars)

        // 3. Merge very short cues with the next piece when they fit together.
        val merged = ArrayList<MutableList<TranscribedWord>>()
        for (piece in pieces) {
            if (piece.isEmpty()) continue
            if (merged.isNotEmpty()) {
                val prev = merged.last()
                val prevText = TextLayout.joinWords(prev.map { it.text })
                val prevDuration = maxOf(prev.last().endMs, prev.first().startMs) - prev.first().startMs
                val gap = piece.first().startMs - prev.last().endMs
                val combinedText = TextLayout.joinWords((prev + piece).map { it.text })
                val combinedDuration = maxOf(piece.last().endMs, prev.first().startMs) - prev.first().startMs
                val prevShort = prevText.length < options.minCharsForSentenceSplit && prevDuration < 1_500L
                if (gap < options.pauseSplitMs && prevShort &&
                    combinedText.length <= maxChars && combinedDuration <= options.maxCueDurationMs
                ) {
                    prev.addAll(piece)
                    continue
                }
            }
            merged += piece.toMutableList()
        }
        if (merged.isEmpty()) return emptyList()

        // 4. Build cues and normalize timings.
        val raw = merged.map { group ->
            val startMs = group.first().startMs.coerceAtLeast(0)
            val endMs = maxOf(group.maxOf { it.endMs }, startMs)
            RawCue(TextLayout.joinWords(group.map { it.text }), startMs, endMs, group.toList())
        }

        val cues = ArrayList<SubtitleCue>(raw.size)
        for (i in raw.indices) {
            val cue = raw[i]
            val start = cue.startMs
            var end = maxOf(cue.endMs, start + options.minCueDurationMs)
            val nextStart = raw.getOrNull(i + 1)?.startMs
            if (nextStart != null && nextStart > start) {
                val cap = nextStart - 40
                if (cap > start) end = minOf(end, cap)
            }
            if (audioDurationMs > 0 && start < audioDurationMs) {
                end = minOf(end, maxOf(audioDurationMs, start + 1))
            }
            if (end <= start) end = start + 1
            val lines = TextLayout.wrapLines(cue.text, options.maxLineChars, options.maxLines)
            cues += SubtitleCue(
                index = i + 1,
                startMs = start,
                endMs = end,
                text = cue.text,
                lines = lines,
                words = cue.words,
            )
        }
        return cues
    }

    /**
     * Splits [words] into balanced cues. Returns the words unchanged when they
     * already fit one cue. Uses dynamic programming to find the minimal number
     * of cues around the requested character/duration budgets, preferring
     * boundaries after punctuation.
     */
    private fun splitBalanced(
        words: List<TranscribedWord>,
        options: CueOptions,
        maxChars: Int,
    ): List<List<TranscribedWord>> {
        if (words.isEmpty()) return emptyList()
        val fullText = TextLayout.joinWords(words.map { it.text })
        val fullDuration = maxOf(words.last().endMs, words.last().startMs) - words.first().startMs
        if (fullText.length <= maxChars && fullDuration <= options.maxCueDurationMs) return listOf(words)
        val n = words.size
        val prefix = IntArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + words[i].text.length
        fun segChars(i: Int, j: Int): Int = prefix[j] - prefix[i] + (j - i - 1)
        fun segDuration(i: Int, j: Int): Long = maxOf(words[j - 1].endMs, words[j - 1].startMs) - words[i].startMs

        val totalChars = fullText.length
        val totalDuration = fullDuration
        val minParts = maxOf(
            ceilDiv(totalChars, maxChars),
            ceilDivLong(totalDuration, options.maxCueDurationMs),
        ).coerceAtLeast(2).coerceAtMost(n)

        var bestParts: List<List<TranscribedWord>>? = null
        var bestCost = Double.MAX_VALUE
        for (k in minParts..minOf(n, minParts + 4)) {
            val targetChars = totalChars.toDouble() / k
            val targetDuration = totalDuration.toDouble() / k
            val dp = Array(k + 1) { DoubleArray(n + 1) { Double.POSITIVE_INFINITY } }
            val prev = Array(k + 1) { IntArray(n + 1) { -1 } }
            dp[0][0] = 0.0
            for (p in 1..k) {
                for (i in p..n) {
                    for (j in (p - 1) until i) {
                        val base = dp[p - 1][j]
                        if (base == Double.POSITIVE_INFINITY) continue
                        val chars = segChars(j, i)
                        val duration = segDuration(j, i)
                        var cost = base
                        if (chars > maxChars) cost += 1_000_000.0 * (chars - maxChars)
                        if (duration > options.maxCueDurationMs) {
                            cost += 1_000_000.0 + 20.0 * (duration - options.maxCueDurationMs)
                        }
                        val charDev = (chars - targetChars) / maxOf(1.0, targetChars)
                        val durDev = (duration - targetDuration) / maxOf(1.0, targetDuration)
                        cost += (charDev * charDev + durDev * durDev) * 120.0
                        if (k > 1 && chars < 10) cost += 200.0
                        if (i < n) {
                            val boundaryWord = words[i - 1].text
                            val niceBoundary = endsWith(boundaryWord, softEndings) || endsWith(boundaryWord, strongEndings)
                            if (!niceBoundary) cost += 10.0
                        }
                        if (cost < dp[p][i]) {
                            dp[p][i] = cost
                            prev[p][i] = j
                        }
                    }
                }
            }
            if (dp[k][n] == Double.POSITIVE_INFINITY) continue
            val parts = ArrayList<List<TranscribedWord>>(k)
            var index = n
            var valid = true
            for (p in k downTo 1) {
                val j = prev[p][index]
                if (j < 0) {
                    valid = false
                    break
                }
                parts += words.subList(j, index)
                index = j
            }
            if (!valid || index != 0) continue
            parts.reverse()
            val fitsLimits = parts.all { part ->
                val len = TextLayout.joinWords(part.map { it.text }).length
                val dur = maxOf(part.last().endMs, part.last().startMs) - part.first().startMs
                len <= maxChars && dur <= options.maxCueDurationMs
            }
            if (dp[k][n] < bestCost) {
                bestCost = dp[k][n]
                bestParts = parts
            }
            if (fitsLimits) return parts
        }
        bestParts?.let { return it }

        // Greedy fallback (should be unreachable for normal inputs).
        val greedy = ArrayList<List<TranscribedWord>>()
        var current = ArrayList<TranscribedWord>()
        for (word in words) {
            val candidate = TextLayout.joinWords((current + word).map { it.text })
            val duration = maxOf(word.endMs, current.firstOrNull()?.startMs ?: word.startMs) -
                (current.firstOrNull()?.startMs ?: word.startMs)
            if (current.isNotEmpty() && (candidate.length > maxChars || duration > options.maxCueDurationMs)) {
                greedy += current
                current = ArrayList()
            }
            current.add(word)
        }
        if (current.isNotEmpty()) greedy += current
        return greedy
    }

    private fun ceilDiv(value: Int, divisor: Int): Int = (value + divisor - 1) / divisor.coerceAtLeast(1)
    private fun ceilDivLong(value: Long, divisor: Long): Int =
        ((value + divisor - 1) / divisor.coerceAtLeast(1)).toInt().coerceAtLeast(1)

    private fun endsWith(word: String, endings: Set<Char>): Boolean {
        var i = word.length - 1
        while (i >= 0 && (word[i] in trailingClosers || word[i].isWhitespace())) i--
        return i >= 0 && word[i] in endings
    }

    private data class RawCue(
        val text: String,
        val startMs: Long,
        val endMs: Long,
        val words: List<TranscribedWord>,
    )
}
