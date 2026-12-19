package com.tkleisas.videotranscriber.app

import com.tkleisas.videotranscriber.core.MediaDecoder
import com.tkleisas.videotranscriber.core.OutputFormat
import com.tkleisas.videotranscriber.core.VadBackend
import java.io.File
import java.util.Properties

/** A media file chosen by the user. On Android this is a private cache copy. */
data class PickedMedia(
    val file: File,
    val displayName: String,
    val sizeBytes: Long,
)

/** Persisted user preferences. */
data class AppSettings(
    val cohereModelPath: String = "",
    val vadModelPath: String = "",
    val language: String = "auto",
    val clean: Boolean = false,
    val format: OutputFormat = OutputFormat.PLAIN,
    val vadBackend: VadBackend = VadBackend.AUTO,
)

object SettingsStore {
    fun load(file: File): AppSettings = runCatching {
        if (!file.isFile) return AppSettings()
        val props = Properties()
        file.inputStream().use { props.load(it) }
        AppSettings(
            cohereModelPath = props.getProperty("cohereModelPath", ""),
            vadModelPath = props.getProperty("vadModelPath", ""),
            language = props.getProperty("language", "auto"),
            clean = props.getProperty("clean", "false").toBoolean(),
            format = OutputFormat.parse(props.getProperty("format", "plain")) ?: OutputFormat.PLAIN,
            vadBackend = VadBackend.parse(props.getProperty("vadBackend", "auto")) ?: VadBackend.AUTO,
        )
    }.getOrDefault(AppSettings())

    fun save(file: File, settings: AppSettings) {
        runCatching {
            file.parentFile?.mkdirs()
            val props = Properties()
            props.setProperty("cohereModelPath", settings.cohereModelPath)
            props.setProperty("vadModelPath", settings.vadModelPath)
            props.setProperty("language", settings.language)
            props.setProperty("clean", settings.clean.toString())
            props.setProperty("format", settings.format.id)
            props.setProperty("vadBackend", settings.vadBackend.id)
            file.outputStream().use { props.store(it, "VideoTranscriber settings") }
        }
    }
}

/** Platform seams: files, dialogs, clipboard, media decoding and model storage. */
interface Platform {
    val isAndroid: Boolean

    /** Writable directory for settings. */
    val userDir: File

    /** Extra directories searched for models (app storage, external files, ...). */
    val extraModelDirs: List<File>

    /** True when model weights are bundled in the app (Android assets). */
    val hasBundledModels: Boolean

    fun createDecoder(): MediaDecoder

    /** Unpacks bundled model assets to a readable location; calls onDone on the main thread. */
    fun ensureBundledModels(onProgress: (String) -> Unit, onDone: () -> Unit)

    /** Opens a picker for an audio or video file. Invokes the callback on the main thread. */
    fun pickMedia(onResult: (PickedMedia?, String?) -> Unit)

    /** Opens a save dialog and writes [text] (UTF-8). Invokes the callback on the main thread. */
    fun saveText(suggestedName: String, text: String, onResult: (Boolean, String?, String?) -> Unit)

    /** Opens a picker for a GGUF model file; on Android the file is copied to app storage. */
    fun pickModelFile(isVad: Boolean, onResult: (File?, String?) -> Unit)

    fun copyToClipboard(text: String)

    fun openUrl(url: String)
}
