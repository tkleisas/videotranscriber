package com.tkleisas.videotranscriber.core

import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.WavCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** Decodes any supported audio/video file into mono PCM at the requested sample rate. */
interface MediaDecoder {
    suspend fun decode(
        file: File,
        targetSampleRateHz: Int = 16_000,
        onProgress: (Float) -> Unit = {},
    ): DecodedMedia
}

/** Built-in WAV decoding (no ffmpeg needed) shared by desktop and Android. */
object WavSupport {
    fun isWav(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(12)
            if (input.read(header) < 12) return@use false
            header.decodeToString(0, 4) == "RIFF" && header.decodeToString(8, 12) == "WAVE"
        }
    }.getOrDefault(false)

    fun decode(file: File, targetSampleRateHz: Int = 16_000): DecodedMedia {
        val decoded = try {
            WavCodec.decode(file.readBytes(), file.name, targetSampleRateHz)
        } catch (t: Throwable) {
            throw MediaDecodingException("Could not decode WAV file ${file.name}: ${t.message}", t)
        }
        return DecodedMedia(
            audio = decoded.audio,
            sourceDurationMs = (decoded.audio.durationSeconds * 1000.0).toLong(),
            sourceName = file.name,
            decoder = "wav",
        )
    }
}

/** Locates ffmpeg/ffprobe binaries: explicit path, env, bundled locations, then PATH. */
object MediaTools {
    fun isWindows(): Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("win")

    fun findFfmpeg(
        explicit: String? = null,
        extraDirs: List<File> = emptyList(),
        env: Map<String, String> = System.getenv(),
    ): File? = findBinary("ffmpeg", explicit, extraDirs, env)

    fun findFfprobe(
        explicitFfmpeg: String? = null,
        extraDirs: List<File> = emptyList(),
        env: Map<String, String> = System.getenv(),
    ): File? {
        val explicitProbe = env["VIDEOTRANSCRIBER_FFPROBE"]
        if (!explicitProbe.isNullOrBlank() && File(explicitProbe).isFile) return File(explicitProbe)
        if (!explicitFfmpeg.isNullOrBlank()) {
            val exe = if (isWindows()) "ffprobe.exe" else "ffprobe"
            val sibling = File(File(explicitFfmpeg).absoluteFile.parentFile, exe)
            if (sibling.isFile) return sibling
        }
        return findBinary("ffprobe", null, extraDirs, env)
    }

    private fun findBinary(
        baseName: String,
        explicit: String?,
        extraDirs: List<File>,
        env: Map<String, String>,
    ): File? {
        val exe = if (isWindows()) "$baseName.exe" else baseName
        val candidates = ArrayList<File>()

        fun addExplicit(value: String?) {
            if (value.isNullOrBlank()) return
            val f = File(value)
            if (f.isFile) candidates += f else {
                candidates += File(f, exe)
                candidates += File(f, "bin/$exe")
            }
        }

        addExplicit(explicit)
        addExplicit(env["VIDEOTRANSCRIBER_" + baseName.uppercase()])
        addExplicit(System.getProperty("videotranscriber.$baseName"))

        fun addDir(dir: File?) {
            if (dir == null) return
            candidates += File(dir, "bin/$exe")
            candidates += File(dir, exe)
            candidates += File(dir, "ffmpeg/$exe")
            candidates += File(dir, "ffmpeg/bin/$exe")
        }

        addDir(System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let(::File))
        addDir(env["APP_HOME"]?.takeIf { it.isNotBlank() }?.let(::File))
        extraDirs.forEach(::addDir)

        // Development / CLI distribution layout: <app>/lib/<jar> or classes dir.
        val codeSource = runCatching {
            val location = MediaTools::class.java.protectionDomain?.codeSource?.location ?: return@runCatching null
            File(location.toURI())
        }.getOrNull()
        if (codeSource != null) {
            var dir: File? = if (codeSource.isFile) codeSource.parentFile?.parentFile else codeSource.parentFile
            repeat(3) {
                if (dir == null) return@repeat
                addDir(dir)
                dir = dir.parentFile
            }
        }
        addDir(File(System.getProperty("user.dir"), "resources/common"))

        for (candidate in candidates) {
            if (candidate.isFile) {
                ensureRunnable(candidate, env)?.let { return it }
            }
        }

        val path = env["PATH"].orEmpty()
        for (dir in path.split(File.pathSeparator)) {
            if (dir.isBlank()) continue
            ensureRunnable(File(dir, exe), env)?.let { return it }
        }
        return null
    }

    /**
     * Returns a runnable version of [file]. Packaged app resources may lose the
     * executable bit (and read-only installs cannot be chmod-ed), so fall back
     * to copying the binary into the user's cache directory once.
     */
    private fun ensureRunnable(file: File, env: Map<String, String>): File? {
        if (!file.isFile) return null
        if (isWindows()) return file
        if (file.canExecute()) return file
        if (file.setExecutable(true) && file.canExecute()) return file
        return runCatching {
            val cacheRoot = env["XDG_CACHE_HOME"]?.takeIf { it.isNotBlank() }?.let(::File)
                ?: File(System.getProperty("user.home"), ".cache")
            val dir = File(cacheRoot, "VideoTranscriber/tools").apply { mkdirs() }
            val target = File(dir, "${file.name}-${file.length()}-${file.lastModified()}")
            if (!target.isFile || !target.canExecute()) {
                val tmp = File(dir, "${target.name}.part-${System.nanoTime()}")
                file.inputStream().use { input -> tmp.outputStream().use { output -> input.copyTo(output, 1 shl 20) } }
                tmp.setExecutable(true)
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
            target.setExecutable(true)
            target.takeIf { it.canExecute() }
        }.getOrNull()
    }
}

/**
 * Desktop media decoder: WAV files use the built-in decoder; everything else
 * (mp3, m4a, mp4, mkv, mov, webm, flac, ogg, ...) is decoded by piping ffmpeg.
 */
class DesktopMediaDecoder(
    private val explicitFfmpeg: String? = null,
    private val extraToolDirs: List<File> = emptyList(),
    private val env: Map<String, String> = System.getenv(),
) : MediaDecoder {
    override suspend fun decode(file: File, targetSampleRateHz: Int, onProgress: (Float) -> Unit): DecodedMedia {
        if (!file.isFile) throw MediaDecodingException("Input file not found: ${file.path}")
        if (WavSupport.isWav(file)) {
            onProgress(1f)
            return WavSupport.decode(file, targetSampleRateHz)
        }
        val ffmpeg = MediaTools.findFfmpeg(explicitFfmpeg, extraToolDirs, env)
            ?: throw MediaDecodingException(
                "ffmpeg was not found. Install ffmpeg (or pass --ffmpeg PATH, or set VIDEOTRANSCRIBER_FFMPEG) " +
                    "to decode non-WAV audio and video files.",
            )
        val ffprobe = MediaTools.findFfprobe(explicitFfmpeg, extraToolDirs, env)
        return withContext(Dispatchers.IO) {
            val sourceDurationMs = ffprobe?.let { probeDurationMs(it, file) } ?: 0L
            val pcm = runFfmpeg(ffmpeg, file, targetSampleRateHz, sourceDurationMs, onProgress)
            if (pcm.isEmpty()) throw MediaDecodingException("ffmpeg produced no audio for ${file.name}")
            val audio = PcmAudio(pcm, targetSampleRateHz, 1)
            val durationMs = if (sourceDurationMs > 0) sourceDurationMs else (audio.durationSeconds * 1000.0).toLong()
            DecodedMedia(audio, durationMs, file.name, "ffmpeg")
        }
    }

    private fun probeDurationMs(ffprobe: File, file: File): Long? = runCatching {
        val process = ProcessBuilder(
            ffprobe.absolutePath, "-v", "error",
            "-show_entries", "format=duration",
            "-of", "default=noprint_wrappers=1:nokey=1",
            file.absolutePath,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        if (process.exitValue() != 0) return@runCatching null
        val seconds = output.lineSequence().map { it.trim() }.firstOrNull { it.toDoubleOrNull() != null }?.toDoubleOrNull()
        seconds?.let { (it * 1000.0).toLong().takeIf { ms -> ms > 0 } }
    }.getOrNull()

    private fun runFfmpeg(
        ffmpeg: File,
        file: File,
        targetSampleRateHz: Int,
        sourceDurationMs: Long,
        onProgress: (Float) -> Unit,
    ): FloatArray {
        val process = try {
            ProcessBuilder(
                ffmpeg.absolutePath,
                "-hide_banner", "-loglevel", "error", "-nostdin",
                "-i", file.absolutePath,
                "-vn", "-ac", "1", "-ar", targetSampleRateHz.toString(),
                "-f", "f32le", "pipe:1",
            ).start()
        } catch (t: Throwable) {
            throw MediaDecodingException("Could not start ffmpeg: ${t.message}", t)
        }
        val errorText = StringBuilder()
        val errThread = thread(name = "ffmpeg-stderr", isDaemon = true) {
            runCatching {
                process.errorStream.bufferedReader().forEachLine { line ->
                    if (errorText.length < 4_000) errorText.append(line).append('\n')
                }
            }
        }
        val pcm = FloatSink()
        val chunk = ByteArray(64 * 1024)
        var carry = ByteArray(0)
        var lastReported = 0f
        try {
            process.inputStream.use { input ->
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    val data = if (carry.isEmpty()) chunk.copyOf(read) else carry + chunk.copyOf(read)
                    val usable = data.size - (data.size % 4)
                    if (usable > 0) {
                        val buf = ByteBuffer.wrap(data, 0, usable).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                        val floats = FloatArray(buf.remaining())
                        buf.get(floats)
                        pcm.add(floats)
                    }
                    carry = if (usable < data.size) data.copyOfRange(usable, data.size) else ByteArray(0)
                    if (sourceDurationMs > 0) {
                        val fraction = (pcm.size.toDouble() / (targetSampleRateHz * sourceDurationMs / 1000.0)).toFloat().coerceIn(0f, 0.99f)
                        if (fraction - lastReported >= 0.02f) {
                            lastReported = fraction
                            onProgress(fraction)
                        }
                    }
                }
            }
            val exit = process.waitFor()
            errThread.join(2_000)
            if (exit != 0) {
                throw MediaDecodingException(
                    "ffmpeg failed (exit $exit) for ${file.name}: ${errorText.toString().trim().take(500)}",
                )
            }
        } catch (t: MediaDecodingException) {
            throw t
        } catch (t: Throwable) {
            process.destroyForcibly()
            throw MediaDecodingException("ffmpeg decoding failed for ${file.name}: ${t.message}", t)
        }
        onProgress(1f)
        return pcm.toArray()
    }

    private class FloatSink {
        private var data = FloatArray(1 shl 16)
        var size = 0
            private set

        fun add(values: FloatArray, count: Int = values.size) {
            if (size + count > data.size) {
                var newSize = data.size * 2
                while (newSize < size + count) newSize *= 2
                data = data.copyOf(newSize)
            }
            values.copyInto(data, size, 0, count)
            size += count
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }
}
