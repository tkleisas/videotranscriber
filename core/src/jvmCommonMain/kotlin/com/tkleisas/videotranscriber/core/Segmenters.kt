package com.tkleisas.videotranscriber.core

import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.SpeechSpan
import com.tkleisas.athina.speech.stt.SileroVad
import com.tkleisas.athina.speech.stt.SileroVadConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/** Finds speech spans (16 kHz sample coordinates) in decoded audio. */
interface SpeechSegmenter {
    val name: String
    suspend fun segment(audio: PcmAudio, onProgress: (Float) -> Unit = {}): List<SpeechSpan>
}

/** Silero VAD v6.2 through transcribe.cpp's VAD role. */
class SileroVadSegmenter(
    private val vad: SileroVad,
    private val config: SileroVadConfig = SileroVadConfig(),
) : SpeechSegmenter {
    override val name: String = "silero"

    override suspend fun segment(audio: PcmAudio, onProgress: (Float) -> Unit): List<SpeechSpan> {
        onProgress(0.1f)
        val spans = vad.segment(audio, config)
        onProgress(1f)
        return spans
    }
}

/**
 * Dependency-free energy VAD fallback (frame RMS with silence hangover).
 * Less robust than Silero on noisy or musical audio, but needs no extra model.
 */
class EnergyVadSegmenter(
    private val thresholdRms: Float = 0.012f,
    private val minSpeechMs: Int = 250,
    private val minSilenceMs: Int = 600,
    private val padMs: Int = 150,
    private val maxSegmentMs: Int = 30_000,
) : SpeechSegmenter {
    override val name: String = "energy"

    override suspend fun segment(audio: PcmAudio, onProgress: (Float) -> Unit): List<SpeechSpan> =
        withContext(Dispatchers.Default) {
            val mono = audio.mono().resample(SAMPLE_RATE)
            val samples = mono.samples
            if (samples.isEmpty()) return@withContext emptyList()
            val frame = (SAMPLE_RATE * FRAME_MS / 1000).coerceAtLeast(1)
            val minSpeechFrames = (minSpeechMs / FRAME_MS).coerceAtLeast(1)
            val minSilenceFrames = (minSilenceMs / FRAME_MS).coerceAtLeast(1)
            val maxFrames = (maxSegmentMs / FRAME_MS).coerceAtLeast(1)
            val padFrames = (padMs / FRAME_MS).coerceAtLeast(0)

            // Pass 1: frame RMS values, used to adapt the threshold to quiet or noisy recordings.
            val frameCount = (samples.size + frame - 1) / frame
            val rmsFrames = FloatArray(frameCount)
            for (f in 0 until frameCount) {
                val start = f * frame
                val end = (start + frame).coerceAtMost(samples.size)
                var sum = 0.0
                for (i in start until end) sum += samples[i].toDouble() * samples[i].toDouble()
                rmsFrames[f] = sqrt(sum / (end - start)).toFloat()
            }
            val sorted = rmsFrames.copyOf()
            sorted.sort()
            val noiseFloor = sorted[(sorted.size * 0.20).toInt().coerceIn(0, sorted.size - 1)]
            val loudLevel = sorted[(sorted.size * 0.90).toInt().coerceIn(0, sorted.size - 1)]
            // Never threshold below twice the noise floor, but scale down for quiet material.
            val effectiveThreshold = maxOf(
                noiseFloor * 2.2f + 0.0005f,
                minOf(thresholdRms, loudLevel * 0.22f),
            )

            val spans = ArrayList<SpeechSpan>()
            var speechStartFrame = -1
            var lastSpeechFrame = -1
            var silentRun = 0

            fun finishSegment() {
                val length = lastSpeechFrame - speechStartFrame + 1
                if (length >= minSpeechFrames && lastSpeechFrame >= speechStartFrame) {
                    val startSample = ((speechStartFrame - padFrames).coerceAtLeast(0)) * frame
                    val endSample = ((lastSpeechFrame + 1 + padFrames) * frame).coerceAtMost(samples.size)
                    if (endSample > startSample) spans += SpeechSpan(startSample, endSample, SAMPLE_RATE)
                }
                speechStartFrame = -1
                lastSpeechFrame = -1
                silentRun = 0
            }

            for (frameIndex in 0 until frameCount) {
                val voice = rmsFrames[frameIndex] >= effectiveThreshold
                if (voice) {
                    if (speechStartFrame < 0) speechStartFrame = frameIndex
                    lastSpeechFrame = frameIndex
                    silentRun = 0
                } else if (speechStartFrame >= 0) {
                    silentRun++
                    if (silentRun >= minSilenceFrames || (frameIndex - speechStartFrame + 1) >= maxFrames) {
                        finishSegment()
                    }
                }
                if (frameIndex % 50 == 0) onProgress(frameIndex.toFloat() / frameCount)
            }
            if (speechStartFrame >= 0) finishSegment()
            onProgress(1f)
            spans
        }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val FRAME_MS = 20
    }
}
