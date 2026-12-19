package com.tkleisas.videotranscriber.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.tkleisas.videotranscriber.core.AndroidMediaDecoder
import com.tkleisas.videotranscriber.core.MediaDecoder
import com.tkleisas.videotranscriber.core.ModelLocator
import java.io.File

class MainActivity : ComponentActivity(), Platform {
    override val isAndroid: Boolean = true
    override val userDir: File get() = filesDir
    override val extraModelDirs: List<File>
        get() = listOf(
            File(filesDir, "models"),
            File(getExternalFilesDir(null) ?: filesDir, "models"),
        )
    override val hasBundledModels: Boolean
        get() = runCatching { assets.list("models")?.any { it.endsWith(".gguf") } == true }.getOrDefault(false)

    override fun createDecoder(): MediaDecoder = AndroidMediaDecoder()

    private data class PendingSave(
        val suggestedName: String,
        val text: String,
        val callback: (Boolean, String?, String?) -> Unit,
    )

    private var pendingSave: PendingSave? = null
    private var pendingPickMedia: ((PickedMedia?, String?) -> Unit)? = null
    private var pendingPickModel: ((File?, String?) -> Unit)? = null
    private var pendingPickModelIsVad = false

    private val pickMediaLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val callback = pendingPickMedia
        pendingPickMedia = null
        if (uri == null) {
            callback?.invoke(null, null)
            return@registerForActivityResult
        }
        Thread {
            try {
                val name = displayName(uri) ?: "input"
                val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
                cacheDir.listFiles()?.filter { it.name.startsWith("media-") }?.forEach { it.delete() }
                val dest = File(cacheDir, "media-${System.currentTimeMillis()}-$safe")
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { out -> input.copyTo(out, 1 shl 20) }
                } ?: error("Could not open the selected file")
                val picked = PickedMedia(dest, name, dest.length())
                runOnUiThread { callback?.invoke(picked, null) }
            } catch (t: Throwable) {
                runOnUiThread { callback?.invoke(null, t.message ?: "Could not read the selected file") }
            }
        }.start()
    }

    private val pickModelLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val callback = pendingPickModel
        pendingPickModel = null
        val isVad = pendingPickModelIsVad
        if (uri == null) {
            callback?.invoke(null, null)
            return@registerForActivityResult
        }
        Thread {
            try {
                val rawName = displayName(uri) ?: ""
                val lower = rawName.lowercase()
                val keyword = if (isVad) "silero" else "cohere"
                val targetName = if ((lower.endsWith(".gguf") || lower.endsWith(".bin")) && lower.contains(keyword)) {
                    rawName
                } else if (isVad) {
                    ModelLocator.SILERO_VAD_NAME
                } else {
                    ModelLocator.COHERE_Q8_NAME
                }
                val dir = File(filesDir, "models").apply { mkdirs() }
                val dest = File(dir, targetName)
                val tmp = File(dir, "$targetName.part")
                contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out, 1 shl 20) }
                } ?: error("Could not open the selected model file")
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                runOnUiThread { callback?.invoke(dest, null) }
            } catch (t: Throwable) {
                runOnUiThread { callback?.invoke(null, "Could not import the model: ${t.message}") }
            }
        }.start()
    }

    private val createDocumentLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        val pending = pendingSave
        pendingSave = null
        if (pending == null) return@registerForActivityResult
        if (uri == null) {
            pending.callback(false, null, null)
            return@registerForActivityResult
        }
        try {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(pending.text) }
                ?: error("Could not open the output file")
            pending.callback(true, displayName(uri) ?: pending.suggestedName, null)
        } catch (t: Throwable) {
            pending.callback(false, null, t.message ?: "Could not save the file")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val background = if (isSystemInDarkTheme()) Color(0xFF171614) else Color(0xFFF6F3EC)
            Box(Modifier.fillMaxSize().background(background).safeDrawingPadding()) {
                VideoTranscriberApp(this@MainActivity)
            }
        }
    }

    override fun ensureBundledModels(onProgress: (String) -> Unit, onDone: () -> Unit) {
        Thread {
            try {
                val names = assets.list("models")?.filter { it.endsWith(".gguf") } ?: emptyList()
                val targetDir = File(filesDir, "models").apply { mkdirs() }
                names.forEachIndexed { index, name ->
                    val target = File(targetDir, name)
                    val assetSize = runCatching { assets.openFd("models/$name").length }.getOrDefault(-1L)
                    val needsCopy = !target.isFile || (assetSize > 0 && target.length() != assetSize)
                    if (needsCopy) {
                        runOnUiThread { onProgress("Unpacking bundled model ${index + 1}/${names.size}: $name") }
                        val tmp = File(targetDir, "$name.part")
                        assets.open("models/$name").use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out, 1 shl 20) }
                        }
                        if (target.exists()) target.delete()
                        if (!tmp.renameTo(target)) {
                            tmp.copyTo(target, overwrite = true)
                            tmp.delete()
                        }
                    }
                }
            } catch (_: Throwable) {
                // Leave models absent; the UI will report the missing model.
            }
            runOnUiThread { onDone() }
        }.start()
    }

    override fun pickMedia(onResult: (PickedMedia?, String?) -> Unit) {
        pendingPickMedia = onResult
        try {
            pickMediaLauncher.launch(arrayOf("audio/*", "video/*"))
        } catch (t: Throwable) {
            pendingPickMedia = null
            onResult(null, t.message ?: "Could not open the file picker")
        }
    }

    override fun saveText(suggestedName: String, text: String, onResult: (Boolean, String?, String?) -> Unit) {
        pendingSave = PendingSave(suggestedName, text, onResult)
        try {
            createDocumentLauncher.launch(suggestedName)
        } catch (t: Throwable) {
            pendingSave = null
            onResult(false, null, t.message ?: "Could not open the save dialog")
        }
    }

    override fun pickModelFile(isVad: Boolean, onResult: (File?, String?) -> Unit) {
        pendingPickModel = onResult
        pendingPickModelIsVad = isVad
        try {
            pickModelLauncher.launch(arrayOf("*/*"))
        } catch (t: Throwable) {
            pendingPickModel = null
            onResult(null, t.message ?: "Could not open the file picker")
        }
    }

    override fun copyToClipboard(text: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("VideoTranscriber", text))
    }

    override fun openUrl(url: String) {
        Toast.makeText(this, url, Toast.LENGTH_SHORT).show()
    }

    private fun displayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) return cursor.getString(index)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
