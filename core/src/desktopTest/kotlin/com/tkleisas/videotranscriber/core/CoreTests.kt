package com.tkleisas.videotranscriber.core

import com.tkleisas.athina.speech.core.DetailedSpeechRecognizer
import com.tkleisas.athina.speech.core.DetailedTranscript
import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.SpeechSpan
import com.tkleisas.athina.speech.core.TimedSegment
import com.tkleisas.athina.speech.core.TimedWord
import com.tkleisas.athina.speech.core.TimestampKind
import com.tkleisas.athina.speech.core.TranscribeOptions
import com.tkleisas.athina.speech.core.WavCodec
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CueBuilderTest {
    private fun w(text: String, start: Long, end: Long) =
        TranscribedWord(text, start, end, 0)

    private fun segment(vararg words: TranscribedWord) =
        TranscribedSegment(0, words.first().startMs, words.last().endMs, words.joinToString(" ") { it.text }, words.toList())

    @Test
    fun groupsShortWordsIntoCuesAtSentenceBoundaries() {
        val cues = CueBuilder.build(
            listOf(
                segment(
                    w("This", 0, 200), w("is", 220, 300), w("a", 320, 350), w("complete", 370, 700),
                    w("sentence.", 720, 1_100), w("Another", 1_200, 1_500), w("one.", 1_520, 1_700),
                ),
            ),
            audioDurationMs = 5_000,
        )
        assertEquals(listOf("This is a complete sentence.", "Another one."), cues.map { it.text })
        assertEquals(listOf(1, 2), cues.map { it.index })
    }

    @Test
    fun splitsOnLongPauses() {
        val cues = CueBuilder.build(
            listOf(segment(w("Hello", 0, 300), w("world", 400, 700), w("again", 2_000, 2_300))),
            audioDurationMs = 5_000,
        )
        assertEquals(listOf("Hello world", "again"), cues.map { it.text })
        assertTrue(cues[0].endMs <= cues[1].startMs)
        // min cue duration extends the 700 ms cue to 800 ms, still before the next start
        assertEquals(800, cues[0].endMs)
        assertEquals(2_800, cues[1].endMs)
    }

    @Test
    fun splitsOnMaximumCueDuration() {
        val words = (0 until 15).map { i -> w("word$i", i * 500L, i * 500L + 500L) }
        val cues = CueBuilder.build(listOf(segment(*words.toTypedArray())), audioDurationMs = 10_000)
        assertEquals(2, cues.size)
        assertTrue(cues.all { it.endMs - it.startMs <= 6_000 })
        // Balanced split: 8 words / 7 words instead of a 12 / 3 greedy tail.
        assertEquals(8, cues[0].words.size)
        assertEquals(7, cues[1].words.size)
        assertEquals("word0 word1 word2 word3 word4 word5 word6 word7", cues[0].text)
        assertEquals("word8 word9 word10 word11 word12 word13 word14", cues[1].text)
    }

    @Test
    fun splitsWhenTextExceedsLimitAndWrapsTwoLines() {
        val words = (0 until 20).map { i -> w("word", i * 200L, i * 200L + 150L) }
        val cues = CueBuilder.build(listOf(segment(*words.toTypedArray())), audioDurationMs = 10_000)
        assertTrue(cues.size >= 2)
        assertTrue(cues.all { it.text.length <= 84 }, cues.joinToString { "${it.text.length}" })
        assertTrue(cues.all { it.lines.size <= 2 })
        assertTrue(cues.all { it.lines.joinToString(" ") == it.text })
        val totalWords = cues.sumOf { it.words.size }
        assertEquals(20, totalWords)
    }

    @Test
    fun wrapsLongCueIntoBalancedTwoLines() {
        val text = "The quick brown fox jumps over the lazy dog near the river bank"
        val lines = TextLayout.wrapLines(text, 42, 2)
        assertEquals(2, lines.size)
        assertEquals(text, lines.joinToString(" "))
        assertTrue(lines.maxOf { it.length } <= 42, lines.toString())
    }

    @Test
    fun respectsNextCueStartForMinimumDuration() {
        val cues = CueBuilder.build(
            listOf(
                segment(
                    w("This", 0, 60), w("is", 70, 120), w("a", 130, 150), w("complete", 160, 300),
                    w("sentence.", 310, 500), w("Next.", 700, 900),
                ),
            ),
            audioDurationMs = 5_000,
        )
        assertEquals(2, cues.size)
        // The first cue would stretch to 800 ms, but is capped 40 ms before the next cue starts.
        assertEquals(500, cues[0].words.last().endMs)
        assertEquals(660, cues[0].endMs)
        assertEquals(700, cues[1].startMs)
        assertTrue(cues[0].endMs <= cues[1].startMs)
        assertEquals(1_500, cues[1].endMs)
    }

    @Test
    fun joinsPunctuationAndCjkWithoutExtraSpaces() {
        assertEquals("Hello, world!", TextLayout.joinWords(listOf("Hello,", "world", "!")))
        assertEquals("Γεια σου;", TextLayout.joinWords(listOf("Γεια", "σου;")))
        assertEquals("你好世界", TextLayout.joinWords(listOf("你好", "世界")))
        assertEquals("你好，世界", TextLayout.joinWords(listOf("你好，", "世界")))
    }

    @Test
    fun emptyInputProducesNoCues() {
        assertEquals(emptyList(), CueBuilder.build(emptyList(), 0))
    }
}

class FormattersTest {
    private val cues = listOf(
        SubtitleCue(1, 0, 1_500, "Hello world.", listOf("Hello world."), emptyList()),
        SubtitleCue(2, 3_723_004, 3_725_500, "Second part.", listOf("Second", "part."), emptyList()),
    )

    private val result = TranscriptionResult(
        sourceName = "clip.mp4",
        sourceDurationMs = 4_000,
        language = "en",
        requestedLanguage = "en",
        clean = false,
        segments = listOf(
            TranscribedSegment(0, 0, 1_500, "Hello world.", listOf(TranscribedWord("Hello", 0, 600, 0), TranscribedWord("world.", 700, 1_500, 0))),
            TranscribedSegment(1, 3_723_004, 3_725_500, "Second part.", emptyList()),
        ),
        cues = cues,
        plainText = "Hello world.\n\nSecond part.\n",
        stats = TranscriptionStats(4.0, 10, 5, 100, 120, 2, 2.5, "silero", "ffmpeg"),
    )

    @Test
    fun timeFormatting() {
        assertEquals("00:00:00,000", TimeFormat.srtTime(0))
        assertEquals("01:02:03,004", TimeFormat.srtTime(3_723_004))
        assertEquals("01:02:03.004", TimeFormat.clockTime(3_723_004))
        assertEquals("0:05", TimeFormat.shortDuration(5_400))
        assertEquals("1:02:03", TimeFormat.shortDuration(3_723_000))
    }

    @Test
    fun srtOutput() {
        val expected = "1\n" +
            "00:00:00,000 --> 00:00:01,500\n" +
            "Hello world.\n\n" +
            "2\n" +
            "01:02:03,004 --> 01:02:05,500\n" +
            "Second\n" +
            "part.\n\n"
        assertEquals(expected, Formatters.srt(cues))
        assertEquals("", Formatters.srt(emptyList()))
    }

    @Test
    fun timestampedOutput() {
        val expected = "[00:00:00.000 --> 00:00:01.500] Hello world.\n" +
            "[01:02:03.004 --> 01:02:05.500] Second part.\n"
        assertEquals(expected, Formatters.timestamped(cues))
    }

    @Test
    fun plainTextGroupsParagraphsByPauseAndLength() {
        val segments = listOf(
            TranscribedSegment(0, 0, 1_000, "First.", emptyList()),
            TranscribedSegment(1, 1_500, 2_500, "Still first.", emptyList()),
            TranscribedSegment(2, 5_000, 6_000, "New paragraph.", emptyList()),
        )
        assertEquals("First. Still first.\n\nNew paragraph.\n", Formatters.plainText(segments))
        assertEquals("", Formatters.plainText(emptyList()))
    }

    @Test
    fun jsonEscapingAndStructure() {
        assertEquals("\"a\\\"b\\\\c\\n\\t\\u0001\"", Formatters.jsonString("a\"b\\c\n\t\u0001"))
        val json = Formatters.json(result.copy(sourceName = "a \"quoted\".mp4"))
        assertTrue(json.contains("\"source\": \"a \\\"quoted\\\".mp4\""), json)
        assertTrue(json.contains("\"language\": \"en\""))
        assertTrue(json.contains("\"requestedLanguage\": \"en\""))
        assertTrue(json.contains("\"style\": \"verbatim\""))
        assertTrue(json.contains("\"segments\": ["))
        assertTrue(json.contains("\"words\": ["))
        assertTrue(json.contains("\"cues\": ["))
        assertTrue(json.contains("\"index\": 1"))
        assertTrue(json.contains("\"lines\": [\"Second\", \"part.\"]"))
        assertTrue(json.contains("\"vadBackend\": \"silero\""))
    }

    @Test
    fun suggestedOutputNames() {
        assertEquals("movie.srt", suggestedOutputName("movie.mp4", OutputFormat.SRT))
        assertEquals("movie.timestamps.txt", suggestedOutputName("/tmp/movie.mp4", OutputFormat.TIMESTAMPS))
        assertEquals("movie.txt", suggestedOutputName("movie", OutputFormat.PLAIN))
    }

    @Test
    fun renderDispatchesByFormat() {
        assertEquals(Formatters.srt(result.cues), result.render(OutputFormat.SRT))
        assertEquals(Formatters.timestamped(result.cues), result.render(OutputFormat.TIMESTAMPS))
        assertEquals(result.plainText, result.render(OutputFormat.PLAIN))
        assertEquals(Formatters.json(result), result.render(OutputFormat.JSON))
    }
}

class EnergyVadSegmenterTest {
    private fun tone(seconds: Double, amplitude: Float = 0.2f, rate: Int = 16_000): FloatArray {
        val n = (seconds * rate).toInt()
        return FloatArray(n) { i -> (amplitude * sin(2.0 * PI * 440.0 * i / rate)).toFloat() }
    }

    private fun silence(seconds: Double): FloatArray = FloatArray((seconds * 16_000).toInt())

    @Test
    fun findsSpeechSpansInSyntheticAudio() = runBlocking {
        val samples = silence(0.5) + tone(1.0) + silence(1.0) + tone(0.6) + silence(0.6)
        val audio = PcmAudio(samples, 16_000)
        val spans = EnergyVadSegmenter(minSilenceMs = 500, padMs = 100).segment(audio)
        assertEquals(2, spans.size)
        // First tone starts at 0.5 s; with 100 ms padding the span starts around 0.4 s.
        assertTrue(spans[0].startMs in 300..450, "start=${spans[0].startMs}")
        assertTrue(spans[0].endMs in 1_500..1_700, "end=${spans[0].endMs}")
        assertTrue(spans[1].startMs >= spans[0].endMs)
        assertTrue(spans[1].startMs in 2_300..2_500, "second start=${spans[1].startMs}")
        assertTrue(spans[1].endMs in 3_100..3_300, "second end=${spans[1].endMs}")
    }

    @Test
    fun silenceOnlyProducesNoSpans() = runBlocking {
        val spans = EnergyVadSegmenter().segment(PcmAudio(FloatArray(16_000 * 2), 16_000))
        assertTrue(spans.isEmpty())
        assertTrue(EnergyVadSegmenter().segment(PcmAudio(FloatArray(0), 16_000)).isEmpty())
    }

    @Test
    fun adaptsThresholdToQuietRecordings() = runBlocking {
        // Quiet clip: speech peak is ~0.009 RMS (below the 0.012 default threshold).
        val quiet = silence(0.5) + tone(1.0, amplitude = 0.009f) + silence(0.8) + tone(0.8, amplitude = 0.009f) + silence(0.5)
        val spans = EnergyVadSegmenter(minSilenceMs = 500, padMs = 50).segment(PcmAudio(quiet, 16_000))
        assertEquals(2, spans.size)
        assertTrue(spans[0].durationMs >= 800, "expected the quiet tone to be detected: ${spans[0]}")
    }

    @Test
    fun normalizesUnexpectedSampleRate() = runBlocking {
        val rate = 44_100
        val samples = FloatArray(rate * 2) { i -> if (i in rate / 2 until rate * 3 / 2) (0.2 * sin(2.0 * PI * 440.0 * i / rate)).toFloat() else 0f }
        val spans = EnergyVadSegmenter(padMs = 0).segment(PcmAudio(samples, rate))
        assertEquals(1, spans.size)
        assertTrue(spans[0].startMs in 400..600, "start=${spans[0].startMs}")
        assertTrue(spans[0].endMs in 1_400..1_600, "end=${spans[0].endMs}")
    }
}

class ModelLocatorTest {
    private fun tempDir(): File = Files.createTempDirectory("vt-models-test").toFile().also { it.deleteOnExit() }

    private fun touch(file: File): File {
        file.parentFile.mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3))
        return file
    }

    @Test
    fun findsModelsInStandardLayoutAndPrefersQ8() {
        val root = tempDir()
        val q4 = touch(File(root, "cohere-nano/cohere-nano-Q4_K_M.gguf"))
        val q8 = touch(File(root, "cohere-nano/cohere-nano-Q8_0.gguf"))
        val vad = touch(File(root, "silero-vad-v6.2-F32.gguf"))
        assertEquals(q8, ModelLocator.findCohere(modelDirs = listOf(root), env = emptyMap()))
        assertEquals(vad, ModelLocator.findSileroVad(modelDirs = listOf(root), env = emptyMap()))
        assertEquals(q8, ModelLocator.findCohere(explicit = File(root, "cohere-nano"), modelDirs = emptyList(), env = emptyMap()))
        assertEquals(q8, ModelLocator.findCohere(explicit = q8, modelDirs = emptyList(), env = emptyMap()))
        assertNotNull(q4)
    }

    @Test
    fun findsModelsFromEnvironmentOverrides() {
        val root = tempDir()
        val q8 = touch(File(root, "nested/any-name-cohere.gguf"))
        val vad = touch(File(root, "vad/silero-vad-v6.2-F32.gguf"))
        assertEquals(
            q8,
            ModelLocator.findCohere(
                modelDirs = emptyList(),
                env = mapOf("VIDEOTRANSCRIBER_MODELS_DIR" to root.absolutePath),
            ),
        )
        assertEquals(
            q8,
            ModelLocator.findCohere(
                modelDirs = emptyList(),
                env = mapOf("COHERE_MODEL" to q8.absolutePath),
            ),
        )
        assertEquals(
            vad,
            ModelLocator.findSileroVad(
                modelDirs = emptyList(),
                env = mapOf("SILERO_VAD_MODEL" to vad.absolutePath),
            ),
        )
    }

    @Test
    fun returnsNullWhenNoModelExists() {
        val root = tempDir()
        assertNull(ModelLocator.findCohere(modelDirs = listOf(root), env = emptyMap()))
        assertNull(ModelLocator.findSileroVad(modelDirs = listOf(root), env = emptyMap()))
    }
}

class TranscriptionPipelineTest {
    private class FakeDecoder(private val seconds: Double) : MediaDecoder {
        var lastTargetRate = 0

        override suspend fun decode(file: File, targetSampleRateHz: Int, onProgress: (Float) -> Unit): DecodedMedia {
            lastTargetRate = targetSampleRateHz
            onProgress(0.5f)
            val samples = FloatArray((seconds * targetSampleRateHz).toInt())
            onProgress(1f)
            return DecodedMedia(PcmAudio(samples, targetSampleRateHz, 1), (seconds * 1000).toLong(), file.name, "fake-decoder")
        }
    }

    private class FakeSegmenter(private val spans: List<SpeechSpan>) : SpeechSegmenter {
        override val name = "fake-vad"
        override suspend fun segment(audio: PcmAudio, onProgress: (Float) -> Unit): List<SpeechSpan> {
            onProgress(1f)
            return spans
        }
    }

    private class FakeRecognizer(
        private val detectedLanguage: String? = "el",
        private val returnWords: Boolean = true,
    ) : DetailedSpeechRecognizer {
        val calls = mutableListOf<Int>()

        override suspend fun transcribeDetailed(
            audio: PcmAudio,
            options: TranscribeOptions,
            timestamps: TimestampKind,
        ): DetailedTranscript {
            calls += audio.samples.size
            val durationMs = (audio.durationSeconds * 1000).toLong()
            val index = calls.size
            val words = if (returnWords) {
                listOf(TimedWord("word$index", 100, 300, 0), TimedWord("end.", 400, 700, 0))
            } else {
                emptyList()
            }
            return DetailedTranscript(
                text = "word$index end.",
                detectedLanguage = detectedLanguage,
                segments = listOf(TimedSegment("word$index end.", 0, durationMs)),
                words = words,
                returnedTimestampKind = if (returnWords) TimestampKind.WORD else TimestampKind.NONE,
                audioSeconds = audio.durationSeconds,
                processingMs = 1,
            )
        }

        override fun close() = Unit
    }

    @Test
    fun transcribesEachSpeechSpanWithAbsoluteTimestamps() = runBlocking {
        val decoder = FakeDecoder(seconds = 6.0)
        val recognizer = FakeRecognizer(detectedLanguage = "el")
        val segmenter = FakeSegmenter(
            listOf(SpeechSpan(16_000, 32_000, 16_000), SpeechSpan(64_000, 96_000, 16_000)),
        )
        val progress = mutableListOf<TranscriptionProgress>()
        val pipeline = TranscriptionPipeline(recognizer, segmenter, decoder)
        val result = pipeline.transcribe(File("sample.mp4"), TranscriptionOptions(language = null)) { progress += it }

        assertEquals(16_000, decoder.lastTargetRate)
        assertEquals(listOf(16_000, 32_000), recognizer.calls)
        assertEquals(2, result.segments.size)

        val first = result.segments[0]
        assertEquals(1_000, first.startMs)
        assertEquals(2_000, first.endMs)
        assertEquals("word1 end.", first.text)
        assertEquals(listOf(1_100L, 1_400L), first.words.map { it.startMs })
        assertEquals(listOf(1_300L, 1_700L), first.words.map { it.endMs })

        val second = result.segments[1]
        assertEquals(4_000, second.startMs)
        assertEquals(6_000, second.endMs)
        assertEquals(listOf(4_100L, 4_400L), second.words.map { it.startMs })
        assertEquals(listOf(4_300L, 4_700L), second.words.map { it.endMs })

        assertEquals("el", result.language)
        assertNull(result.requestedLanguage)
        assertEquals(listOf("word1 end.", "word2 end."), result.cues.map { it.text })
        assertEquals("fake-decoder", result.stats.decoder)
        assertEquals("fake-vad", result.stats.vadBackend)
        assertEquals(2, result.stats.speechSegments)
        assertEquals(3.0, result.stats.speechSeconds, 0.01)

        val stages = progress.map { it.stage }
        assertTrue(Stage.DECODING in stages && Stage.VAD in stages && Stage.TRANSCRIBING in stages && Stage.DONE in stages)
        assertEquals(1f, progress.last().fraction)
        assertTrue(progress.any { it.stage == Stage.TRANSCRIBING && it.segmentIndex == 1 && it.segmentCount == 2 })
        assertTrue(progress.any { it.stage == Stage.TRANSCRIBING && it.segmentIndex == 2 && it.segmentCount == 2 })
    }

    @Test
    fun synthesizesWordsWhenRecognizerReturnsNone() = runBlocking {
        val recognizer = FakeRecognizer(returnWords = false)
        val pipeline = TranscriptionPipeline(recognizer, FakeSegmenter(listOf(SpeechSpan(0, 32_000, 16_000))), FakeDecoder(3.0))
        val result = pipeline.transcribe(File("silentish.wav"))
        assertEquals(1, result.segments.size)
        val words = result.segments[0].words
        assertEquals(listOf("word1", "end."), words.map { it.text })
        assertEquals(0, words.first().startMs)
        assertEquals(2_000, words.last().endMs)
        assertEquals("el", result.language)
    }

    @Test
    fun noSpeechProducesEmptyResult() = runBlocking {
        val recognizer = FakeRecognizer()
        val pipeline = TranscriptionPipeline(recognizer, FakeSegmenter(emptyList()), FakeDecoder(2.0))
        val result = pipeline.transcribe(File("silence.wav"))
        assertTrue(recognizer.calls.isEmpty())
        assertTrue(result.segments.isEmpty())
        assertTrue(result.cues.isEmpty())
        assertEquals("", result.plainText)
        assertNull(result.language)
        assertEquals("", result.render(OutputFormat.SRT))
    }

    @Test
    fun explicitLanguageOverridesDetectionAndCleanFlagIsPassed() = runBlocking {
        var seenClean = false
        val recognizer = object : DetailedSpeechRecognizer {
            override suspend fun transcribeDetailed(audio: PcmAudio, options: TranscribeOptions, timestamps: TimestampKind): DetailedTranscript {
                seenClean = options.clean
                assertEquals("en", options.language)
                assertEquals(TimestampKind.WORD, timestamps)
                return DetailedTranscript("Hello.", null, emptyList(), listOf(TimedWord("Hello.", 0, 500)), TimestampKind.WORD, 1.0, 1)
            }

            override fun close() = Unit
        }
        val pipeline = TranscriptionPipeline(recognizer, FakeSegmenter(listOf(SpeechSpan(0, 16_000, 16_000))), FakeDecoder(1.0))
        val result = pipeline.transcribe(File("a.wav"), TranscriptionOptions(language = "en", clean = true))
        assertTrue(seenClean)
        assertEquals("en", result.language)
        assertEquals("en", result.requestedLanguage)
        assertEquals("Hello.", result.cues.single().text)
    }

    @Test
    fun srtRenderingFromPipeline() = runBlocking {
        val pipeline = TranscriptionPipeline(
            FakeRecognizer(detectedLanguage = null),
            FakeSegmenter(listOf(SpeechSpan(16_000, 32_000, 16_000))),
            FakeDecoder(3.0),
        )
        val result = pipeline.transcribe(File("clip.mp4"))
        val srt = result.render(OutputFormat.SRT)
        // Word span 1100..1700 ms is extended to the 800 ms minimum cue duration.
        assertEquals(
            "1\n00:00:01,100 --> 00:00:01,900\nword1 end.\n\n",
            srt,
        )
    }
}

class DesktopMediaDecoderTest {
    private fun tempFile(suffix: String): File =
        File.createTempFile("vt-media-", suffix).also { it.deleteOnExit() }

    @Test
    fun decodesWavWithoutFfmpeg() = runBlocking {
        val rate = 44_100
        val samples = FloatArray(rate) { i -> (0.25 * sin(2.0 * PI * 440.0 * i / rate)).toFloat() }
        val wav = tempFile(".wav")
        wav.writeBytes(WavCodec.encode(PcmAudio(samples, rate)))
        val decoder = DesktopMediaDecoder(explicitFfmpeg = "/nonexistent/ffmpeg")
        val decoded = decoder.decode(wav, 16_000)
        assertEquals("wav", decoded.decoder)
        assertEquals(16_000, decoded.audio.sampleRateHz)
        assertEquals(1, decoded.audio.channels)
        assertEquals(1.0, decoded.audio.durationSeconds, 0.05)
        assertTrue(decoded.audio.rms() > 0.05)
    }

    @Test
    fun fallsBackToFfmpegForCompressedAudioWhenAvailable() = runBlocking {
        val ffmpeg = MediaTools.findFfmpeg() ?: return@runBlocking
        val wav = tempFile(".wav")
        val m4a = tempFile(".m4a")
        val rate = 44_100
        val samples = FloatArray(rate * 2) { i -> (0.3 * sin(2.0 * PI * 330.0 * i / rate)).toFloat() }
        wav.writeBytes(WavCodec.encode(PcmAudio(samples, rate)))
        val process = ProcessBuilder(
            ffmpeg.absolutePath, "-y", "-v", "error", "-i", wav.absolutePath, "-c:a", "aac", "-b:a", "96k", m4a.absolutePath,
        ).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        process.waitFor()
        if (process.exitValue() != 0) error("ffmpeg failed: $out")

        val decoder = DesktopMediaDecoder()
        val decoded = decoder.decode(m4a, 16_000)
        assertEquals("ffmpeg", decoded.decoder)
        assertEquals(16_000, decoded.audio.sampleRateHz)
        assertEquals(2.0, decoded.audio.durationSeconds, 0.25)
        assertTrue(decoded.audio.rms() > 0.05)
        assertTrue(decoded.sourceDurationMs in 1_500..2_500)
    }

    @Test
    fun findsOrRepairsNonExecutableBundledTool() {
        val dir = Files.createTempDirectory("vt-tools-").toFile().also { it.deleteOnExit() }
        val script = File(dir, "ffmpeg")
        script.writeText("#!/bin/sh\necho fake-ffmpeg\n")
        script.setExecutable(false)
        val found = MediaTools.findFfmpeg(explicit = script.absolutePath, env = emptyMap())
        assertNotNull(found)
        assertTrue(found!!.canExecute(), "expected an executable ffmpeg path, got $found")
        val executableOriginal = File(dir, "ffprobe").apply {
            writeText("#!/bin/sh\necho fake-ffprobe\n")
            setExecutable(true)
        }
        assertEquals(executableOriginal, MediaTools.findFfprobe(env = mapOf("VIDEOTRANSCRIBER_FFPROBE" to executableOriginal.absolutePath)))
    }

    @Test
    fun missingFfmpegGivesActionableError() = runBlocking {
        val input = tempFile(".mp3")
        input.writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03))
        val decoder = DesktopMediaDecoder(explicitFfmpeg = "/nonexistent/ffmpeg", env = emptyMap())
        val error = assertFailsWith<MediaDecodingException> { decoder.decode(input) }
        assertTrue(error.message!!.contains("ffmpeg"), error.message)
    }
}
