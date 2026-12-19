package com.tkleisas.videotranscriber.app

import com.tkleisas.videotranscriber.core.DesktopMediaDecoder
import com.tkleisas.videotranscriber.core.MediaDecoder
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File

/** Desktop platform services: config paths, AWT file dialogs, clipboard, ffmpeg-based decoder. */
class DesktopPlatform : Platform {
    override val isAndroid: Boolean = false

    override val userDir: File = run {
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        val override = System.getenv("VIDEOTRANSCRIBER_CONFIG_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
        (override ?: if (isWindows) {
            File(System.getenv("APPDATA")?.takeIf { it.isNotBlank() } ?: System.getProperty("user.home"), "VideoTranscriber")
        } else {
            val xdg = System.getenv("XDG_CONFIG_HOME")
            val base = if (!xdg.isNullOrBlank()) File(xdg) else File(System.getProperty("user.home"), ".config")
            File(base, "VideoTranscriber")
        }).also { it.mkdirs() }
    }

    override val extraModelDirs: List<File> = listOf(
        File(userDir, "models"),
        File(System.getProperty("user.dir"), "models"),
        File(System.getProperty("user.dir"), "resources/common/models"),
    )

    override val hasBundledModels: Boolean = false

    override fun createDecoder(): MediaDecoder = DesktopMediaDecoder(
        extraToolDirs = listOf(userDir, File(System.getProperty("user.dir"), "resources/common")),
    )

    override fun ensureBundledModels(onProgress: (String) -> Unit, onDone: () -> Unit) {
        onDone()
    }

    override fun pickMedia(onResult: (PickedMedia?, String?) -> Unit) {
        try {
            val dialog = FileDialog(null as Frame?, "Choose audio or video file", FileDialog.LOAD)
            dialog.isVisible = true
            val name = dialog.file
            val directory = dialog.directory
            if (name == null || directory == null) {
                onResult(null, null)
                return
            }
            val file = File(directory, name)
            if (!file.isFile) {
                onResult(null, "File not found: ${file.path}")
                return
            }
            onResult(PickedMedia(file, file.name, file.length()), null)
        } catch (t: Throwable) {
            onResult(null, t.message ?: "Could not open the file dialog")
        }
    }

    override fun saveText(suggestedName: String, text: String, onResult: (Boolean, String?, String?) -> Unit) {
        try {
            val dialog = FileDialog(null as Frame?, "Save transcription", FileDialog.SAVE)
            dialog.file = suggestedName
            dialog.isVisible = true
            val name = dialog.file
            val directory = dialog.directory
            if (name == null || directory == null) {
                onResult(false, null, null)
                return
            }
            val file = File(directory, name)
            file.writeText(text, Charsets.UTF_8)
            onResult(true, file.name, null)
        } catch (t: Throwable) {
            onResult(false, null, t.message ?: "Could not write the file")
        }
    }

    override fun pickModelFile(isVad: Boolean, onResult: (File?, String?) -> Unit) {
        try {
            val dialog = FileDialog(null as Frame?, if (isVad) "Choose Silero VAD model" else "Choose Cohere model", FileDialog.LOAD)
            dialog.isVisible = true
            val name = dialog.file
            val directory = dialog.directory
            if (name == null || directory == null) {
                onResult(null, null)
                return
            }
            val file = File(directory, name)
            if (!file.isFile) {
                onResult(null, "Model file not found: ${file.path}")
                return
            }
            onResult(file, null)
        } catch (t: Throwable) {
            onResult(null, t.message ?: "Could not open the file dialog")
        }
    }

    override fun copyToClipboard(text: String) {
        runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        }
    }

    override fun openUrl(url: String) {
        runCatching {
            val file = File(url)
            if (file.exists() && Desktop.isDesktopSupported()) Desktop.getDesktop().open(file)
        }
    }
}
