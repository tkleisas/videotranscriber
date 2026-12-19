package com.tkleisas.videotranscriber.cli

import com.tkleisas.videotranscriber.core.CueOptions
import com.tkleisas.videotranscriber.core.DesktopMediaDecoder
import com.tkleisas.videotranscriber.core.MediaDecodingException
import com.tkleisas.videotranscriber.core.ModelLocator
import com.tkleisas.videotranscriber.core.ModelNotFoundException
import com.tkleisas.videotranscriber.core.OutputFormat
import com.tkleisas.videotranscriber.core.Stage
import com.tkleisas.videotranscriber.core.TimeFormat
import com.tkleisas.videotranscriber.core.TranscriptionOptions
import com.tkleisas.videotranscriber.core.TranscriptionProgress
import com.tkleisas.videotranscriber.core.VadBackend
import com.tkleisas.videotranscriber.core.VadOptions
import com.tkleisas.videotranscriber.core.VideoTranscriberEngine
import com.tkleisas.videotranscriber.core.languageLabel
import com.tkleisas.videotranscriber.core.suggestedOutputName
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Locale
import kotlin.system.exitProcess

private val USAGE = """
    VideoTranscriber ${BuildInfo.version} — offline speech-to-text with Cohere Transcribe 2 Nano

    Usage:
      videotranscriber <input-audio-or-video> [options]

    Output:
      -o, --output PATH        output file (default: <input-name>.<ext> next to the input)
      -f, --format FORMAT      plain | timestamps | srt | json  (default: plain)
                               plain -> .txt, timestamps -> .timestamps.txt, srt -> .srt, json -> .json
          --stdout             print the result to stdout instead of writing a file
      -q, --quiet              suppress progress and summary output

    Transcription:
      -l, --lang CODE          language: auto, en, el, fr, de, it, es, pt, nl, pl, zh, ja, ko, vi, ar
                               (default: auto)
          --clean              clean transcript style (removes fillers and repetitions)
          --verbatim           verbatim transcript style (default)
      -m, --model PATH         Cohere Nano GGUF file or directory (default: auto-discover)
          --vad-model PATH     Silero VAD GGUF file or directory (default: auto-discover)
          --vad BACKEND        auto | silero | energy  (default: auto: Silero, else energy fallback)
      -t, --threads N          inference threads (default: 2-4 depending on CPU cores)

    Subtitles / timestamps:
          --max-line-chars N   maximum characters per subtitle line (default: 42)
          --max-cue-ms N       maximum subtitle cue duration in ms (default: 6000)

    Media decoding:
          --ffmpeg PATH        ffmpeg binary for non-WAV files (default: bundled or PATH)

    Other:
      -h, --help               show this help
          --version            show version

    Model discovery:
      The Cohere model (cohere-nano-Q8_0.gguf) and Silero VAD model (silero-vad-v6.2-F32.gguf) are
      looked up via --model/--vad-model, COHERE_MODEL / SILERO_VAD_MODEL, VIDEOTRANSCRIBER_MODELS_DIR,
      bundled app resources, ~/.config/VideoTranscriber/models and ./models.
      Run scripts/fetch-models.sh to download them.
""".trimIndent()

private data class CliArgs(
    var input: String? = null,
    var output: String? = null,
    var format: OutputFormat = OutputFormat.PLAIN,
    var language: String? = null,
    var clean: Boolean = false,
    var model: String? = null,
    var vadModel: String? = null,
    var vadBackend: VadBackend = VadBackend.AUTO,
    var threads: Int? = null,
    var ffmpeg: String? = null,
    var useStdout: Boolean = false,
    var quiet: Boolean = false,
    var maxLineChars: Int? = null,
    var maxCueMs: Long? = null,
    var help: Boolean = false,
    var version: Boolean = false,
)

private class UsageException(message: String) : Exception(message)

fun main(args: Array<String>) {
    val exitCode = runCli(args)
    if (exitCode != 0) exitProcess(exitCode)
}

private fun runCli(args: Array<String>): Int {
    val parsed = try {
        parseArgs(args)
    } catch (e: UsageException) {
        System.err.println("Error: ${e.message}\n")
        System.err.println(USAGE)
        return 2
    }
    if (parsed.help) {
        println(USAGE)
        return 0
    }
    if (parsed.version) {
        println("VideoTranscriber ${BuildInfo.version}")
        return 0
    }
    val inputPath = parsed.input ?: run {
        System.err.println("Error: no input file given.\n")
        System.err.println(USAGE)
        return 2
    }
    return try {
        runBlocking { transcribe(parsed, File(inputPath)) }
        0
    } catch (e: ModelNotFoundException) {
        System.err.println("Error: ${e.message}")
        1
    } catch (e: MediaDecodingException) {
        System.err.println("Error: ${e.message}")
        1
    } catch (e: Exception) {
        System.err.println("Error: ${e.message ?: e.javaClass.simpleName}")
        1
    }
}

private fun parseArgs(args: Array<String>): CliArgs {
    val out = CliArgs()
    var i = 0
    fun nextValue(flag: String): String {
        val value = args.getOrNull(++i) ?: throw UsageException("$flag requires a value")
        return value
    }
    while (i < args.size) {
        val arg = args[i]
        when (arg) {
            "-h", "--help" -> out.help = true
            "--version" -> out.version = true
            "-o", "--output" -> out.output = nextValue(arg)
            "-f", "--format" -> {
                val value = nextValue(arg)
                out.format = OutputFormat.parse(value)
                    ?: throw UsageException("unknown format '$value' (expected plain, timestamps, srt or json)")
            }
            "-l", "--lang", "--language" -> {
                val value = nextValue(arg)
                out.language = if (value.equals("auto", true) || value.isBlank()) null else value.lowercase()
            }
            "--clean" -> out.clean = true
            "--verbatim" -> out.clean = false
            "-m", "--model" -> out.model = nextValue(arg)
            "--vad-model" -> out.vadModel = nextValue(arg)
            "--vad" -> {
                val value = nextValue(arg)
                out.vadBackend = VadBackend.parse(value)
                    ?: throw UsageException("unknown VAD backend '$value' (expected auto, silero or energy)")
            }
            "-t", "--threads" -> {
                out.threads = nextValue(arg).toIntOrNull()?.takeIf { it > 0 }
                    ?: throw UsageException("--threads requires a positive integer")
            }
            "--ffmpeg" -> out.ffmpeg = nextValue(arg)
            "--stdout" -> out.useStdout = true
            "-q", "--quiet" -> out.quiet = true
            "--max-line-chars" -> {
                out.maxLineChars = nextValue(arg).toIntOrNull()?.takeIf { it >= 10 }
                    ?: throw UsageException("--max-line-chars requires an integer >= 10")
            }
            "--max-cue-ms" -> {
                out.maxCueMs = nextValue(arg).toLongOrNull()?.takeIf { it >= 500 }
                    ?: throw UsageException("--max-cue-ms requires an integer >= 500")
            }
            "--" -> {
                for (rest in args.drop(i + 1)) {
                    if (out.input != null) throw UsageException("multiple input files are not supported")
                    out.input = rest
                }
                i = args.size
            }
            else -> {
                if (arg.startsWith("-") && arg.length > 1) throw UsageException("unknown option '$arg'")
                if (out.input != null) throw UsageException("multiple input files are not supported")
                out.input = arg
            }
        }
        i++
    }
    return out
}

private suspend fun transcribe(args: CliArgs, input: File) {
    if (!input.isFile) throw IllegalArgumentException("Input file not found: ${input.path}")

    val model = ModelLocator.findCohere(explicit = args.model?.let(::File))
        ?: throw ModelNotFoundException(
            "Cohere Transcribe 2 Nano model (${ModelLocator.COHERE_Q8_NAME}) not found. " +
                "Run scripts/fetch-models.sh, pass --model PATH, or set COHERE_MODEL. " +
                "Searched: " + ModelLocator.defaultModelDirs().joinToString(", ") { it.path },
        )
    val vadModel = ModelLocator.findSileroVad(explicit = args.vadModel?.let(::File))
    if (args.vadBackend == VadBackend.SILERO && vadModel == null) {
        throw ModelNotFoundException(
            "Silero VAD model (${ModelLocator.SILERO_VAD_NAME}) not found. " +
                "Run scripts/fetch-models.sh, pass --vad-model PATH, or use --vad energy.",
        )
    }

    val cueOptions = CueOptions(
        maxLineChars = args.maxLineChars ?: CueOptions().maxLineChars,
        maxCueDurationMs = args.maxCueMs ?: CueOptions().maxCueDurationMs,
    )
    val options = TranscriptionOptions(
        language = args.language,
        clean = args.clean,
        format = args.format,
        vad = VadOptions(backend = args.vadBackend),
        cues = cueOptions,
    )

    val decoder = DesktopMediaDecoder(explicitFfmpeg = args.ffmpeg)
    val engine = VideoTranscriberEngine(
        cohereModelFile = model,
        sileroModelFile = vadModel,
        threads = args.threads,
        decoder = decoder,
    )
    var lastMessage = ""
    val result = try {
        engine.use {
            it.transcribe(input, options) { progress ->
                if (!args.quiet) reportProgress(progress, lastMessage)?.let { message -> lastMessage = message }
            }
        }
    } finally {
        // engine.use closes the engine; nothing else to clean up.
    }

    val rendered = result.render(args.format)
    if (args.useStdout) {
        print(rendered)
        if (rendered.isNotEmpty() && !rendered.endsWith("\n")) println()
        if (!args.quiet) printSummary(result, args.format, null)
        return
    }

    val outputFile = resolveOutputFile(args.output, input, args.format)
    outputFile.parentFile?.mkdirs()
    outputFile.writeText(rendered, Charsets.UTF_8)
    println(outputFile.absolutePath)
    if (!args.quiet) printSummary(result, args.format, outputFile)
}

private fun reportProgress(progress: TranscriptionProgress, lastMessage: String): String? {
    val message = when (progress.stage) {
        Stage.TRANSCRIBING -> progress.message
        Stage.DONE -> ""
        else -> progress.message
    }
    if (message.isEmpty() || message == lastMessage) return null
    System.err.println("[${
        when (progress.stage) {
            Stage.DECODING -> "1/3"
            Stage.VAD -> "2/3"
            Stage.TRANSCRIBING -> "3/3"
            else -> "..."
        }
    }] $message")
    return message
}

private fun printSummary(
    result: com.tkleisas.videotranscriber.core.TranscriptionResult,
    format: OutputFormat,
    outputFile: File?,
) {
    val stats = result.stats
    val realtime = if (stats.totalMs > 0) stats.audioSeconds / (stats.totalMs / 1000.0) else 0.0
    System.err.println(
        "Done: ${result.segments.size} speech segment(s), ${result.cues.size} cue(s), " +
            "format=${format.id}, language=${if (result.language != null) "${result.language} (${languageLabel(result.language)})" else "auto"}",
    )
    System.err.println(
        "Timing: audio ${TimeFormat.shortDuration(result.sourceDurationMs)} " +
            "(${fmt(result.stats.audioSeconds)} s), decoded in ${stats.decodeMs} ms, " +
            "VAD ${stats.vadBackend} in ${stats.vadMs} ms, transcribed in ${stats.transcribeMs} ms, " +
            "total ${fmt(stats.totalMs / 1000.0)} s (${fmt(realtime)}x realtime)",
    )
    if (outputFile != null) {
        System.err.println("Output: ${outputFile.absolutePath}")
    }
}

private fun fmt(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

private fun resolveOutputFile(explicit: String?, input: File, format: OutputFormat): File {
    val inputDir = input.absoluteFile.parentFile ?: File(".")
    if (explicit == null) return File(inputDir, suggestedOutputName(input.name, format))
    val target = File(explicit)
    return if (target.isDirectory) File(target, suggestedOutputName(input.name, format)) else target
}
