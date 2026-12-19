package com.tkleisas.videotranscriber.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tkleisas.videotranscriber.core.ModelLocator
import com.tkleisas.videotranscriber.core.OutputFormat
import com.tkleisas.videotranscriber.core.Stage
import com.tkleisas.videotranscriber.core.TranscriptionOptions
import com.tkleisas.videotranscriber.core.TranscriptionProgress
import com.tkleisas.videotranscriber.core.TranscriptionResult
import com.tkleisas.videotranscriber.core.VadBackend
import com.tkleisas.videotranscriber.core.VadOptions
import com.tkleisas.videotranscriber.core.VideoTranscriberEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

data class AppState(
    val cohereModel: File? = null,
    val vadModel: File? = null,
    val selectedFile: PickedMedia? = null,
    /** "auto" or an ISO language code. */
    val language: String = "auto",
    val clean: Boolean = false,
    val format: OutputFormat = OutputFormat.PLAIN,
    val vadBackend: VadBackend = VadBackend.AUTO,
    val running: Boolean = false,
    val progress: Float = 0f,
    val stageText: String = "",
    val progressStage: Stage? = null,
    val progressSegment: Int = 0,
    val progressSegmentCount: Int = 0,
    val result: TranscriptionResult? = null,
    val resultText: String = "",
    val error: String? = null,
    val info: String? = null,
    val preparingModels: Boolean = false,
) {
    val canTranscribe: Boolean
        get() = !running && selectedFile != null && cohereModel != null && !preparingModels
}

class AppController(private val platform: Platform, private val scope: CoroutineScope) {
    var state by mutableStateOf(AppState())
        private set

    private val settingsFile = File(platform.userDir, "settings.properties")
    private var settings = AppSettings()
    private var engine: VideoTranscriberEngine? = null
    private var engineKey: Pair<String, String?>? = null
    private var transcribeJob: Job? = null

    init {
        settings = SettingsStore.load(settingsFile)
        state = state.copy(
            language = settings.language.ifBlank { "auto" },
            clean = settings.clean,
            format = settings.format,
            vadBackend = settings.vadBackend,
        )
        refreshModels()
        prepareBundledModels()
    }

    private fun persist() {
        SettingsStore.save(settingsFile, settings)
    }

    private fun modelDirs(): List<File> =
        ModelLocator.defaultModelDirs(extraDirs = platform.extraModelDirs + File(platform.userDir, "models"))

    private fun refreshModels() {
        val dirs = modelDirs()
        val cohere = ModelLocator.findCohere(
            explicit = settings.cohereModelPath.takeIf { it.isNotBlank() }?.let(::File),
            modelDirs = dirs,
        )
        val vad = ModelLocator.findSileroVad(
            explicit = settings.vadModelPath.takeIf { it.isNotBlank() }?.let(::File),
            modelDirs = dirs,
        )
        state = state.copy(cohereModel = cohere, vadModel = vad)
    }

    private fun prepareBundledModels() {
        if (!platform.hasBundledModels) return
        state = state.copy(preparingModels = true, info = "Preparing bundled model files…")
        platform.ensureBundledModels(
            onProgress = { message ->
                scope.launch(Dispatchers.Main.immediate) {
                    state = state.copy(info = message)
                }
            },
            onDone = {
                refreshModels()
                state = state.copy(
                    preparingModels = false,
                    info = if (state.cohereModel != null) "Bundled models are ready." else null,
                    error = if (state.cohereModel == null) "Bundled model files could not be prepared." else state.error,
                )
            },
        )
    }

    fun selectFile() {
        if (state.running) return
        platform.pickMedia { picked, error ->
            if (picked != null) {
                state = state.copy(
                    selectedFile = picked,
                    result = null,
                    resultText = "",
                    error = null,
                    info = null,
                    progress = 0f,
                    stageText = "",
                )
            } else if (error != null) {
                state = state.copy(error = error)
            }
        }
    }

    fun clearFile() {
        if (state.running) return
        state = state.copy(selectedFile = null, result = null, resultText = "", stageText = "", progress = 0f)
    }

    fun importModel(isVad: Boolean) {
        if (state.running) return
        state = state.copy(info = if (isVad) "Choose the Silero VAD GGUF model…" else "Choose the Cohere Nano GGUF model…")
        platform.pickModelFile(isVad) { file, error ->
            if (file != null) {
                settings = if (isVad) {
                    settings.copy(vadModelPath = file.absolutePath)
                } else {
                    settings.copy(cohereModelPath = file.absolutePath)
                }
                persist()
                refreshModels()
                state = state.copy(info = "Model ready: ${file.name}")
            } else if (error != null) {
                state = state.copy(error = error, info = null)
            } else {
                state = state.copy(info = null)
            }
        }
    }

    fun clearModelOverride(isVad: Boolean) {
        settings = if (isVad) settings.copy(vadModelPath = "") else settings.copy(cohereModelPath = "")
        persist()
        refreshModels()
    }

    fun setLanguage(code: String) {
        settings = settings.copy(language = code)
        persist()
        state = state.copy(language = code)
    }

    fun setClean(clean: Boolean) {
        settings = settings.copy(clean = clean)
        persist()
        state = state.copy(clean = clean)
    }

    fun setFormat(format: OutputFormat) {
        settings = settings.copy(format = format)
        persist()
        val result = state.result
        state = state.copy(
            format = format,
            resultText = if (result != null) result.render(format) else state.resultText,
        )
    }

    fun setVadBackend(backend: VadBackend) {
        settings = settings.copy(vadBackend = backend)
        persist()
        state = state.copy(vadBackend = backend)
    }

    fun transcribe() {
        val snapshot = state
        if (snapshot.running) return
        val media = snapshot.selectedFile ?: return
        val cohere = snapshot.cohereModel ?: run {
            state = state.copy(error = "Cohere model not found. Import ${ModelLocator.COHERE_Q8_NAME} first.")
            return
        }
        state = state.copy(
            running = true,
            error = null,
            info = null,
            progress = 0f,
            stageText = "Starting…",
            progressStage = null,
            progressSegment = 0,
            progressSegmentCount = 0,
            result = null,
            resultText = "",
        )
        transcribeJob = scope.launch {
            try {
                val vadFile = snapshot.vadModel
                val key = cohere.absolutePath to vadFile?.absolutePath
                if (engine == null || engineKey != key) {
                    engine?.close()
                    engine = VideoTranscriberEngine(
                        cohereModelFile = cohere,
                        sileroModelFile = vadFile,
                        decoder = platform.createDecoder(),
                    )
                    engineKey = key
                }
                val activeEngine = engine ?: error("Engine unavailable")
                val options = TranscriptionOptions(
                    language = snapshot.language.takeIf { it.isNotBlank() && it != "auto" },
                    clean = snapshot.clean,
                    format = snapshot.format,
                    vad = VadOptions(backend = snapshot.vadBackend),
                )
                val result = activeEngine.transcribe(media.file, options) { progress ->
                    scope.launch(Dispatchers.Main.immediate) {
                        if (state.running) applyProgress(progress)
                    }
                }
                state = state.copy(
                    running = false,
                    result = result,
                    resultText = result.render(state.format),
                    progress = 1f,
                    stageText = if (result.segments.isEmpty()) "No speech detected" else "Done",
                    progressStage = Stage.DONE,
                )
            } catch (e: CancellationException) {
                state = state.copy(running = false, stageText = "Cancelled", progress = 0f, progressStage = null)
                throw e
            } catch (t: Throwable) {
                state = state.copy(
                    running = false,
                    error = t.message ?: t.javaClass.simpleName,
                    stageText = "",
                    progress = 0f,
                    progressStage = null,
                )
            }
        }
    }

    private fun applyProgress(progress: TranscriptionProgress) {
        val label = when (progress.stage) {
            Stage.DECODING -> progress.message
            Stage.VAD -> progress.message
            Stage.TRANSCRIBING -> progress.message
            Stage.FORMATTING -> "Building output…"
            Stage.DONE -> "Done"
        }
        state = state.copy(
            progress = progress.fraction.coerceIn(0f, 1f),
            stageText = label,
            progressStage = progress.stage,
            progressSegment = progress.segmentIndex,
            progressSegmentCount = progress.segmentCount,
        )
    }

    fun cancel() {
        if (!state.running) return
        state = state.copy(stageText = "Cancelling…")
        transcribeJob?.cancel()
    }

    fun saveResult() {
        val result = state.result ?: return
        val format = state.format
        val suggested = result.suggestedOutputName(format)
        platform.saveText(suggested, state.resultText) { ok, savedName, error ->
            if (ok) {
                state = state.copy(info = "Saved ${savedName ?: suggested}", error = null)
            } else if (error != null) {
                state = state.copy(error = error)
            }
        }
    }

    fun copyResult() {
        if (state.resultText.isEmpty()) return
        platform.copyToClipboard(state.resultText)
        state = state.copy(info = "Copied to clipboard")
    }

    fun clearInfo() {
        state = state.copy(info = null)
    }

    fun clearError() {
        state = state.copy(error = null)
    }

    fun openModelsFolder() {
        runCatching { platform.userDir.mkdirs() }
        platform.openUrl(platform.userDir.absolutePath)
    }

    fun close() {
        transcribeJob?.cancel()
        runCatching { engine?.close() }
        engine = null
    }
}
