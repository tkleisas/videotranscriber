package com.tkleisas.videotranscriber.core

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import com.tkleisas.athina.speech.core.PcmAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteOrder

/**
 * Android media decoder: WAV uses the built-in decoder; any other audio or
 * video container supported by the platform (mp4, m4a, mkv, webm, mp3, ...)
 * is decoded through MediaExtractor + MediaCodec. Needs no ffmpeg.
 */
class AndroidMediaDecoder : MediaDecoder {
    override suspend fun decode(file: File, targetSampleRateHz: Int, onProgress: (Float) -> Unit): DecodedMedia {
        if (!file.isFile) throw MediaDecodingException("Input file not found: ${file.path}")
        if (WavSupport.isWav(file)) {
            onProgress(1f)
            return WavSupport.decode(file, targetSampleRateHz)
        }
        return withContext(Dispatchers.IO) { decodeWithCodec(file, targetSampleRateHz, onProgress) }
    }

    private fun decodeWithCodec(file: File, targetSampleRateHz: Int, onProgress: (Float) -> Unit): DecodedMedia {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                val candidateMime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
                if (candidateMime.startsWith("audio/")) {
                    trackIndex = i
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                throw MediaDecodingException("No audio track found in ${file.name}")
            }
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/unknown"
            val sourceDurationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                (format.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(0L)
            } else {
                0L
            }
            var outputSampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                16_000
            }
            var outputChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            val sink = FloatSink()
            var inputDone = false
            var outputDone = false
            var lastReported = 0f
            val bufferInfo = MediaCodec.BufferInfo()

            while (!outputDone) {
                var fedInput = false
                if (!inputDone) {
                    // Feed without blocking; if the codec's input queue is full we
                    // block on the output side instead (avoids a 10 ms stall per frame).
                    val inIndex = decoder.dequeueInputBuffer(0)
                    if (inIndex >= 0) {
                        fedInput = true
                        val inputBuffer = decoder.getInputBuffer(inIndex)
                        if (inputBuffer == null) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, 0)
                        } else {
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                decoder.queueInputBuffer(inIndex, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(bufferInfo, if (fedInput) 0L else 10_000L)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFormat = decoder.outputFormat
                        if (newFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            outputSampleRate = newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                        }
                        if (newFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            outputChannels = newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            newFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            pcmEncoding = newFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIndex >= 0 -> {
                        if (bufferInfo.size > 0) {
                            val outBuffer = decoder.getOutputBuffer(outIndex)
                            if (outBuffer != null) {
                                outBuffer.position(bufferInfo.offset)
                                outBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val fb = outBuffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
                                    val floats = FloatArray(fb.remaining())
                                    fb.get(floats)
                                    sink.addMono(floats, outputChannels, float = true)
                                } else {
                                    val sb = outBuffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                                    val shorts = ShortArray(sb.remaining())
                                    sb.get(shorts)
                                    sink.addMono(shorts, outputChannels, float = false)
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                        if (sourceDurationMs > 0 && bufferInfo.presentationTimeUs > 0) {
                            val fraction = (bufferInfo.presentationTimeUs / 1000.0 / sourceDurationMs)
                                .toFloat().coerceIn(0f, 0.99f)
                            if (fraction - lastReported >= 0.02f) {
                                lastReported = fraction
                                onProgress(fraction)
                            }
                        }
                    }
                }
            }
            if (sink.size == 0) throw MediaDecodingException("Android decoder produced no audio for ${file.name}")
            val pcm = PcmAudio(sink.toArray(), outputSampleRate, 1)
            val audio = pcm.resample(targetSampleRateHz)
            onProgress(1f)
            val durationMs = if (sourceDurationMs > 0) sourceDurationMs else (audio.durationSeconds * 1000.0).toLong()
            return DecodedMedia(audio, durationMs, file.name, "android-mediacodec:$mime")
        } catch (e: MediaDecodingException) {
            throw e
        } catch (t: Throwable) {
            throw MediaDecodingException("Could not decode ${file.name} on Android: ${t.message}", t)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private class FloatSink {
        private var data = FloatArray(1 shl 16)
        var size = 0
            private set

        fun addMono(samples: ShortArray, channels: Int, float: Boolean) {
            if (float) return
            val ch = channels.coerceAtLeast(1)
            val frames = samples.size / ch
            ensure(frames)
            val inv = 1f / ch / 32768f
            for (f in 0 until frames) {
                var sum = 0f
                val base = f * ch
                for (c in 0 until ch) sum += samples[base + c]
                data[size++] = sum * inv
            }
        }

        fun addMono(samples: FloatArray, channels: Int, float: Boolean) {
            if (!float) return
            val ch = channels.coerceAtLeast(1)
            val frames = samples.size / ch
            ensure(frames)
            val inv = 1f / ch
            for (f in 0 until frames) {
                var sum = 0f
                val base = f * ch
                for (c in 0 until ch) sum += samples[base + c]
                data[size++] = sum * inv
            }
        }

        private fun ensure(extra: Int) {
            if (size + extra <= data.size) return
            var newSize = data.size * 2
            while (newSize < size + extra) newSize *= 2
            data = data.copyOf(newSize)
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }
}
