package com.tkleisas.videotranscriber.core

import com.tkleisas.athina.speech.core.DetailedSpeechRecognizer
import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.TimedWord
import com.tkleisas.athina.speech.core.TimestampKind
import com.tkleisas.athina.speech.core.TranscribeOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * Full offline transcription pipeline:
 * decode media -> 16 kHz mono PCM -> VAD speech spans -> Cohere Nano on each
 * speech span (with word timestamps) -> absolute-time words -> subtitle cues.
 */
class TranscriptionPipeline(
    private val recognizer: DetailedSpeechRecognizer,
    private val segmenter: SpeechSegmenter,
    private val decoder: MediaDecoder,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    suspend fun transcribe(
        file: File,
        options: TranscriptionOptions = TranscriptionOptions(),
        onProgress: (TranscriptionProgress) -> Unit = {},
    ): TranscriptionResult {
        val startedAt = elapsedMs()
        onProgress(TranscriptionProgress(Stage.DECODING, 0f, message = "Decoding ${file.name}"))
        val decodeStart = elapsedMs()
        val decoded = decoder.decode(file, SAMPLE_RATE) { progress ->
            onProgress(
                TranscriptionProgress(
                    stage = Stage.DECODING,
                    fraction = (progress.coerceIn(0f, 1f) * 0.08f),
                    message = "Decoding ${file.name}",
                ),
            )
        }
        val audio = decoded.audio.mono().resample(SAMPLE_RATE)
        val decodeMs = elapsedMs() - decodeStart

        onProgress(TranscriptionProgress(Stage.VAD, 0.08f, message = "Detecting speech (${segmenter.name})"))
        val vadStart = elapsedMs()
        val spans = segmenter.segment(audio) { progress ->
            onProgress(
                TranscriptionProgress(
                    stage = Stage.VAD,
                    fraction = 0.08f + progress.coerceIn(0f, 1f) * 0.05f,
                    message = "Detecting speech (${segmenter.name})",
                ),
            )
        }
        val vadMs = elapsedMs() - vadStart

        val totalMs = maxOf(decoded.sourceDurationMs, (audio.durationSeconds * 1000.0).toLong())
        val transcribed = ArrayList<TranscribedSegment>()
        val transcribeOptions = TranscribeOptions(language = options.language, clean = options.clean)
        var transcribeMs = 0L
        var detectedLanguage: String? = null
        var speechSamples = 0L

        for ((spanIndex, span) in spans.withIndex()) {
            currentCoroutineContext().ensureActive()
            val startSample = span.startSample.coerceIn(0, audio.samples.size)
            val endSample = span.endSample.coerceIn(0, audio.samples.size)
            if (endSample <= startSample) continue
            speechSamples += (endSample - startSample)
            val segAudio = audio.sliceFrames(startSample, endSample)
            val segStartMs = startSample * 1000L / SAMPLE_RATE
            val segDurationMs = (endSample - startSample) * 1000L / SAMPLE_RATE
            onProgress(
                TranscriptionProgress(
                    stage = Stage.TRANSCRIBING,
                    fraction = 0.13f + 0.82f * spanIndex / spans.size.coerceAtLeast(1),
                    segmentIndex = spanIndex + 1,
                    segmentCount = spans.size,
                    message = "Transcribing speech segment ${spanIndex + 1}/${spans.size}",
                ),
            )
            val mark = elapsedMs()
            val detailed = recognizer.transcribeDetailed(segAudio, transcribeOptions, TimestampKind.WORD)
            transcribeMs += elapsedMs() - mark
            if (detectedLanguage == null && !detailed.detectedLanguage.isNullOrBlank()) {
                detectedLanguage = detailed.detectedLanguage
            }
            val text = detailed.text.trim()
            if (text.isEmpty()) continue
            val words = absoluteWords(detailed.words, segStartMs, segDurationMs, text, transcribed.size)
            transcribed += TranscribedSegment(
                index = transcribed.size,
                startMs = segStartMs,
                endMs = segStartMs + segDurationMs,
                text = text,
                words = words,
            )
        }
        currentCoroutineContext().ensureActive()

        onProgress(TranscriptionProgress(Stage.FORMATTING, 0.96f, message = "Building output"))
        val cues = CueBuilder.build(transcribed, totalMs, options.cues)
        val plainText = Formatters.plainText(transcribed)
        val language = options.language?.takeIf { it.isNotBlank() && !it.equals("auto", true) }
            ?: detectedLanguage
            ?: inferLanguage(plainText)
        val totalElapsed = elapsedMs() - startedAt
        val result = TranscriptionResult(
            sourceName = decoded.sourceName.ifBlank { file.name },
            sourceDurationMs = totalMs,
            language = language,
            requestedLanguage = options.language?.takeIf { it.isNotBlank() && !it.equals("auto", true) },
            clean = options.clean,
            segments = transcribed,
            cues = cues,
            plainText = plainText,
            stats = TranscriptionStats(
                audioSeconds = totalMs / 1000.0,
                decodeMs = decodeMs,
                vadMs = vadMs,
                transcribeMs = transcribeMs,
                totalMs = totalElapsed,
                speechSegments = transcribed.size,
                speechSeconds = speechSamples.toDouble() / SAMPLE_RATE,
                vadBackend = segmenter.name,
                decoder = decoded.decoder,
            ),
        )
        onProgress(
            TranscriptionProgress(
                Stage.DONE,
                1f,
                segmentIndex = spans.size,
                segmentCount = spans.size,
                message = "Transcription complete",
            ),
        )
        return result
    }

    private fun absoluteWords(
        rawWords: List<TimedWord>,
        segStartMs: Long,
        segDurationMs: Long,
        text: String,
        segmentIndex: Int,
    ): List<TranscribedWord> {
        val mapped = ArrayList<TranscribedWord>(rawWords.size)
        for (word in rawWords) {
            val token = word.text.trim()
            if (token.isEmpty()) continue
            val relativeStart = word.startMs.coerceIn(0, segDurationMs)
            val relativeEnd = word.endMs.coerceIn(relativeStart, segDurationMs)
            mapped += TranscribedWord(
                text = token,
                startMs = segStartMs + relativeStart,
                endMs = segStartMs + relativeEnd,
                segmentIndex = segmentIndex,
            )
        }
        if (mapped.isNotEmpty()) return mapped

        // Fallback when the engine returned no word rows: spread the tokens evenly.
        val tokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val totalChars = tokens.sumOf { it.length }.coerceAtLeast(1)
        var consumed = 0
        val fallback = ArrayList<TranscribedWord>(tokens.size)
        for (token in tokens) {
            val start = segStartMs + segDurationMs * consumed / totalChars
            consumed += token.length
            val end = segStartMs + segDurationMs * consumed / totalChars
            fallback += TranscribedWord(token, start, maxOf(start, end), segmentIndex)
        }
        return fallback
    }

    companion object {
        const val SAMPLE_RATE = 16_000

        private fun inferLanguage(text: String): String? =
            if (text.any { it in '\u0370'..'\u03FF' || it in '\u1F00'..'\u1FFF' }) "el" else null
    }
}
