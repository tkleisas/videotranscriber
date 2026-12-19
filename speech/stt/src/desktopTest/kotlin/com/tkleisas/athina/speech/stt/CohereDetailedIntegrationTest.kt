package com.tkleisas.athina.speech.stt

import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.TranscribeOptions
import com.tkleisas.athina.speech.core.TimestampKind
import com.tkleisas.athina.speech.core.WavCodec
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Integration tests against the real models when they are present in ./models. */
class CohereDetailedIntegrationTest {
    private fun repoRoot(): File? {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile
        }
        return null
    }

    private fun cohereModel(root: File): File? =
        File(root, "models/cohere-nano/cohere-nano-Q8_0.gguf").takeIf { it.isFile }

    private fun vadModel(root: File): File? =
        File(root, "models/silero-vad-v6.2-F32.gguf").takeIf { it.isFile }

    private fun sampleAudio(root: File): File? = listOf(
        File(root, "../LocalSpeechRecognition/audio/fleurs_el_partial/test/11975033357961157293.wav"),
        File(root, "../Projects/LocalSpeechRecognition/audio/fleurs_el_partial/test/11975033357961157293.wav"),
    ).firstOrNull { it.isFile }

    @Test
    fun bundledResourcePathMatchesPlatform() {
        assertEquals("/native/linux-x64/libcohere_jni.so", CohereLibrary.bundledResourcePath("Linux", "amd64"))
        assertEquals("/native/windows-x64/cohere_jni.dll", CohereLibrary.bundledResourcePath("Windows 11", "amd64"))
        assertEquals("/native/linux-arm64/libcohere_jni.so", CohereLibrary.bundledResourcePath("Linux", "aarch64"))
    }

    @Test
    fun sileroVadReturnsNoSpansForSilence() = runBlocking {
        val root = repoRoot() ?: return@runBlocking
        val model = vadModel(root) ?: return@runBlocking
        SileroVad(model.absolutePath).use { vad ->
            val silence = PcmAudio(FloatArray(16_000 * 2), 16_000)
            val spans = vad.segment(silence)
            assertTrue(spans.isEmpty(), "silence should contain no speech, got $spans")
        }
    }

    @Test
    fun sileroVadAndDetailedTranscriptionOnSpeechClip() = runBlocking {
        val root = repoRoot() ?: return@runBlocking
        val vadFile = vadModel(root) ?: return@runBlocking
        val audioFile = sampleAudio(root) ?: return@runBlocking
        val clip = WavCodec.decode(audioFile.readBytes(), audioFile.name, targetSampleRateHz = 16_000).audio

        SileroVad(vadFile.absolutePath).use { vad ->
            val spans = vad.segment(clip)
            assertTrue(spans.isNotEmpty(), "expected speech spans")
            assertTrue(spans.all { it.startSample >= 0 && it.endSample <= clip.samples.size && it.endSample > it.startSample })
            assertTrue(spans.first().startMs < 3_000, "speech should start near the beginning: ${spans.first()}")
        }

        val model = cohereModel(root) ?: return@runBlocking
        CohereSpeechRecognizer(model.absolutePath, threads = 4).use { recognizer ->
            val detailed = recognizer.transcribeDetailed(
                clip.sliceFrames(0, 16_000 * 6),
                TranscribeOptions(language = "el"),
                TimestampKind.WORD,
            )
            assertTrue(detailed.text.isNotEmpty(), "expected transcript text")
            assertTrue(detailed.words.isNotEmpty(), "expected word timestamps")
            assertEquals(TimestampKind.WORD, detailed.returnedTimestampKind)
            assertTrue(detailed.words.all { it.startMs <= it.endMs && it.endMs <= 6_100 })
            assertTrue(detailed.words.zipWithNext().all { (a, b) -> b.startMs >= a.startMs - 50 })
        }
    }
}
