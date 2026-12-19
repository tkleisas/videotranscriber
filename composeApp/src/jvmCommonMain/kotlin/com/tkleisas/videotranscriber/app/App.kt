package com.tkleisas.videotranscriber.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tkleisas.videotranscriber.core.OutputFormat
import com.tkleisas.videotranscriber.core.SUPPORTED_LANGUAGES
import com.tkleisas.videotranscriber.core.TimeFormat
import com.tkleisas.videotranscriber.core.TranscriptionResult
import com.tkleisas.videotranscriber.core.VadBackend
import com.tkleisas.videotranscriber.core.languageLabel
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

private val LightColors = lightColorScheme(
    primary = Color(0xFF2C6E6A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB2DFDB),
    onPrimaryContainer = Color(0xFF0B2E2B),
    secondary = Color(0xFF9A5B22),
    onSecondary = Color.White,
    background = Color(0xFFF6F3EC),
    onBackground = Color(0xFF1E1C18),
    surface = Color(0xFFFFFDF8),
    onSurface = Color(0xFF1E1C18),
    surfaceVariant = Color(0xFFEDE8DD),
    onSurfaceVariant = Color(0xFF55504A),
    outline = Color(0xFF8A847A),
    error = Color(0xFFB3261E),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7FCFC8),
    onPrimary = Color(0xFF062B29),
    primaryContainer = Color(0xFF1E4F4C),
    onPrimaryContainer = Color(0xFFB2DFDB),
    secondary = Color(0xFFE7B27C),
    onSecondary = Color(0xFF4A2A0A),
    background = Color(0xFF171614),
    onBackground = Color(0xFFEAE5DB),
    surface = Color(0xFF211F1C),
    onSurface = Color(0xFFEAE5DB),
    surfaceVariant = Color(0xFF2D2A25),
    onSurfaceVariant = Color(0xFFBBB4A8),
    outline = Color(0xFF8A847A),
    error = Color(0xFFF2B8B5),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
)

@Composable
fun VideoTranscriberApp(platform: Platform) {
    val scope = rememberCoroutineScope()
    val controller = remember { AppController(platform, scope) }
    DisposableEffect(Unit) { onDispose { controller.close() } }
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            AppContent(controller.state, controller, platform)
        }
    }
}

@Composable
private fun AppContent(state: AppState, controller: AppController, platform: Platform) {
    LaunchedEffect(state.info) {
        if (state.info != null) {
            delay(4_500)
            controller.clearInfo()
        }
    }
    LaunchedEffect(state.error) {
        if (state.error != null) {
            delay(10_000)
            controller.clearError()
        }
    }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 940.dp).fillMaxWidth()) {
                Header()
                Spacer(Modifier.height(12.dp))
                Banners(state, controller)
                ModelsCard(state, controller, platform)
                Spacer(Modifier.height(12.dp))
                InputCard(state, controller)
                Spacer(Modifier.height(12.dp))
                OptionsCard(state, controller)
                Spacer(Modifier.height(12.dp))
                ActionCard(state, controller)
                if (state.result != null) {
                    Spacer(Modifier.height(12.dp))
                    ResultCard(state, controller)
                }
                Spacer(Modifier.height(14.dp))
                Footer()
            }
        }
    }
}

@Composable
private fun Header() {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text("VideoTranscriber", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = cs.onBackground)
            Text(
                "Offline transcription and subtitles with Cohere Transcribe 2 Nano",
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
        }
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(cs.primaryContainer).padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text("v${BuildInfo.version}", color = cs.onPrimaryContainer, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun Banners(state: AppState, controller: AppController) {
    val cs = MaterialTheme.colorScheme
    val error = state.error
    if (error != null) {
        Spacer(Modifier.height(10.dp))
        Surface(shape = RoundedCornerShape(12.dp), color = cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(error, color = cs.onErrorContainer, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = controller::clearError) { Text("Dismiss", color = cs.onErrorContainer) }
            }
        }
    }
    val info = state.info
    if (info != null) {
        Spacer(Modifier.height(10.dp))
        Surface(shape = RoundedCornerShape(12.dp), color = cs.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(info, color = cs.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = controller::clearInfo) { Text("Dismiss") }
            }
        }
    }
}

@Composable
private fun ModelsCard(state: AppState, controller: AppController, platform: Platform) {
    SectionCard("Models") {
        ModelRow(
            title = "Cohere Transcribe 2 Nano (Q8_0)",
            subtitle = "Speech recognition · 14 languages · ~528 MB",
            file = state.cohereModel,
            missingNote = if (state.preparingModels) "Preparing…" else "Not found",
            statusColor = if (state.cohereModel != null) OkColor else MissingColor,
            actionLabel = if (state.cohereModel != null) "Change…" else "Import…",
            enabled = !state.running && !state.preparingModels,
            onAction = { controller.importModel(false) },
        )
        Spacer(Modifier.height(10.dp))
        ModelRow(
            title = "Silero VAD v6.2",
            subtitle = "Voice activity detection · ~1 MB · optional (energy VAD fallback)",
            file = state.vadModel,
            missingNote = "Not found — energy fallback",
            statusColor = if (state.vadModel != null) OkColor else WarnColor,
            actionLabel = if (state.vadModel != null) "Change…" else "Import…",
            enabled = !state.running && !state.preparingModels,
            onAction = { controller.importModel(true) },
        )
        if (state.cohereModel == null && !state.preparingModels) {
            Spacer(Modifier.height(10.dp))
            val cs = MaterialTheme.colorScheme
            Text(
                if (platform.isAndroid) {
                    "Bundled APKs unpack the model automatically. Otherwise import cohere-nano-Q8_0.gguf or copy it to the app's files/models folder."
                } else {
                    "Run scripts/fetch-models.sh and place cohere-nano-Q8_0.gguf in ./models/cohere-nano/ or ~/.config/VideoTranscriber/models/, or import it above."
                },
                fontSize = 12.sp,
                color = cs.onSurfaceVariant,
            )
        }
    }
}

private val OkColor = Color(0xFF2E7D32)
private val WarnColor = Color(0xFFC77700)
private val MissingColor = Color(0xFFC62828)

@Composable
private fun ModelRow(
    title: String,
    subtitle: String,
    file: File?,
    missingNote: String,
    statusColor: Color,
    actionLabel: String,
    enabled: Boolean,
    onAction: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(statusColor))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = cs.onSurface)
            Text(subtitle, fontSize = 12.sp, color = cs.onSurfaceVariant)
            Text(
                file?.absolutePath ?: missingNote,
                fontSize = 11.sp,
                color = if (file != null) cs.onSurfaceVariant else statusColor,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = onAction, enabled = enabled, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
            Text(actionLabel, fontSize = 13.sp)
        }
    }
}

@Composable
private fun InputCard(state: AppState, controller: AppController) {
    val cs = MaterialTheme.colorScheme
    SectionCard("Audio / video input") {
        val media = state.selectedFile
        if (media == null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Choose an audio or video file: WAV, MP3, M4A, FLAC, OGG, MP4, MKV, MOV, WebM…",
                    fontSize = 13.sp,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Button(onClick = controller::selectFile, enabled = !state.running) { Text("Choose file…") }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(media.displayName, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${formatBytes(media.sizeBytes)} · ${media.file.absolutePath}",
                        fontSize = 11.sp,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = controller::selectFile, enabled = !state.running, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                    Text("Change", fontSize = 13.sp)
                }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = controller::clearFile, enabled = !state.running) { Text("Clear", fontSize = 13.sp) }
            }
        }
    }
}

@Composable
private fun OptionsCard(state: AppState, controller: AppController) {
    val enabled = !state.running
    SectionCard("Options") {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 640.dp) {
                Row(Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        LanguageBlock(state, enabled, controller)
                        Spacer(Modifier.height(12.dp))
                        StyleBlock(state, enabled, controller)
                    }
                    Spacer(Modifier.width(28.dp))
                    Column(Modifier.weight(1f)) {
                        FormatBlock(state, enabled, controller)
                        Spacer(Modifier.height(12.dp))
                        VadBlock(state, enabled, controller)
                    }
                }
            } else {
                Column {
                    LanguageBlock(state, enabled, controller)
                    Spacer(Modifier.height(12.dp))
                    StyleBlock(state, enabled, controller)
                    Spacer(Modifier.height(12.dp))
                    FormatBlock(state, enabled, controller)
                    Spacer(Modifier.height(12.dp))
                    VadBlock(state, enabled, controller)
                }
            }
        }
    }
}

@Composable
private fun LanguageBlock(state: AppState, enabled: Boolean, controller: AppController) {
    OptionLabel("Language")
    LanguageDropdown(current = state.language, enabled = enabled, onSelect = controller::setLanguage)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StyleBlock(state: AppState, enabled: Boolean, controller: AppController) {
    val cs = MaterialTheme.colorScheme
    OptionLabel("Transcript style")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ChoiceChip("Verbatim", selected = !state.clean, enabled = enabled) { controller.setClean(false) }
        ChoiceChip("Clean", selected = state.clean, enabled = enabled) { controller.setClean(true) }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        if (state.clean) "Removes fillers, repetitions and false starts"
        else "Keeps fillers and repetitions (default)",
        fontSize = 12.sp,
        color = cs.onSurfaceVariant,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FormatBlock(state: AppState, enabled: Boolean, controller: AppController) {
    OptionLabel("Output format")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutputFormat.entries.forEach { format ->
            ChoiceChip(format.label, selected = state.format == format, enabled = enabled) { controller.setFormat(format) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VadBlock(state: AppState, enabled: Boolean, controller: AppController) {
    val cs = MaterialTheme.colorScheme
    OptionLabel("Voice activity detection")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ChoiceChip("Auto", selected = state.vadBackend == VadBackend.AUTO, enabled = enabled) { controller.setVadBackend(VadBackend.AUTO) }
        ChoiceChip("Silero", selected = state.vadBackend == VadBackend.SILERO, enabled = enabled) { controller.setVadBackend(VadBackend.SILERO) }
        ChoiceChip("Energy", selected = state.vadBackend == VadBackend.ENERGY, enabled = enabled) { controller.setVadBackend(VadBackend.ENERGY) }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        when (state.vadBackend) {
            VadBackend.AUTO ->
                if (state.vadModel != null) "Uses Silero when available, else energy fallback"
                else "Silero model not found — energy VAD fallback will be used"
            VadBackend.SILERO ->
                if (state.vadModel != null) "Neural VAD (best quality)"
                else "Requires the Silero VAD model"
            VadBackend.ENERGY -> "Threshold-based fallback VAD (no extra model)"
        },
        fontSize = 12.sp,
        color = cs.onSurfaceVariant,
    )
}

@Composable
private fun OptionLabel(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun LanguageDropdown(current: String, enabled: Boolean, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val label = if (current == "auto") "Auto detect" else "$current — ${languageLabel(current)}"
    Box {
        OutlinedButton(
            onClick = { expanded = true },
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(label, fontSize = 13.sp)
            Spacer(Modifier.width(6.dp))
            Text("▾", fontSize = 12.sp, color = cs.onSurfaceVariant)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SUPPORTED_LANGUAGES.forEach { option ->
                val code = option.code ?: "auto"
                DropdownMenuItem(
                    text = { Text(if (option.code == null) option.label else "${option.code} — ${option.label}", fontSize = 14.sp) },
                    onClick = {
                        expanded = false
                        onSelect(code)
                    },
                )
            }
        }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val background = if (selected) cs.primary else cs.surface
    val foreground = if (selected) cs.onPrimary else cs.onSurface
    val borderColor = if (selected) cs.primary else cs.outline.copy(alpha = 0.55f)
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            label,
            color = if (enabled) foreground else foreground.copy(alpha = 0.4f),
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun ActionCard(state: AppState, controller: AppController) {
    val cs = MaterialTheme.colorScheme
    SectionCard(null) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = controller::transcribe,
                enabled = state.canTranscribe,
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(if (state.result != null) "Transcribe again" else "Transcribe", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            if (state.running) {
                Spacer(Modifier.width(10.dp))
                OutlinedButton(onClick = controller::cancel, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("Cancel")
                }
            }
            Spacer(Modifier.weight(1f))
            val media = state.selectedFile
            if (media != null && !state.running) {
                Text(
                    "Output: ${suggestedName(media.displayName, state.format)}",
                    fontSize = 12.sp,
                    color = cs.onSurfaceVariant,
                )
            }
        }
        if (state.cohereModel == null && !state.preparingModels) {
            Spacer(Modifier.height(8.dp))
            Text("Place or import the Cohere model to enable transcription.", fontSize = 12.sp, color = cs.onSurfaceVariant)
        }
        if (state.running || state.stageText.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { state.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(state.stageText.ifEmpty { "Working…" }, fontSize = 12.sp, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                if (state.running) {
                    Text("${(state.progress * 100).toInt()}%", fontSize = 12.sp, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultCard(state: AppState, controller: AppController) {
    val cs = MaterialTheme.colorScheme
    val result = state.result ?: return
    SectionCard("Result") {
        OptionLabel("Preview / save format")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutputFormat.entries.forEach { format ->
                ChoiceChip(format.label, selected = state.format == format, enabled = !state.running) { controller.setFormat(format) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(summaryLine(result), fontSize = 12.sp, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = cs.surfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 340.dp),
        ) {
            SelectionContainer {
                Box(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                    Text(
                        state.resultText.ifEmpty { "(no speech detected — output is empty)" },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = cs.onSurface,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = controller::saveResult,
                enabled = state.resultText.isNotEmpty() && !state.running,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            ) { Text("Save as…") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(
                onClick = controller::copyResult,
                enabled = state.resultText.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            ) { Text("Copy") }
        }
    }
}

@Composable
private fun Footer() {
    val cs = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Text(
            "Runs fully on this device · VideoTranscriber is free software under GPL-3.0 · " +
                "Cohere Transcribe 2 Nano (Apache-2.0) · Silero VAD (MIT) · transcribe.cpp (MIT)",
            fontSize = 11.sp,
            color = cs.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Text(
            "VideoTranscriber ${BuildInfo.version}" + if (BuildInfo.shortHash.isNotBlank()) " (${BuildInfo.shortHash})" else "",
            fontSize = 11.sp,
            color = cs.onSurfaceVariant.copy(alpha = 0.8f),
        )
    }
}

@Composable
private fun SectionCard(title: String?, content: @Composable ColumnScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

private fun summaryLine(result: TranscriptionResult): String {
    val stats = result.stats
    val realtime = if (stats.totalMs > 0) stats.audioSeconds / (stats.totalMs / 1000.0) else 0.0
    val language = result.language?.let { "$it (${languageLabel(it)})" } ?: "Auto"
    return "${TimeFormat.shortDuration(result.sourceDurationMs)} audio · " +
        "${result.segments.size} speech segment(s) · ${result.cues.size} cue(s) · " +
        "language: $language · VAD: ${stats.vadBackend} · ${String.format(Locale.ROOT, "%.1f", realtime)}x realtime · " +
        "${String.format(Locale.ROOT, "%.2f", stats.totalMs / 1000.0)} s total"
}

private fun suggestedName(displayName: String, format: OutputFormat): String {
    val dot = displayName.lastIndexOf('.')
    val base = if (dot > 0) displayName.substring(0, dot) else displayName
    return "$base.${format.extension}"
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_073_741_824L -> String.format(Locale.ROOT, "%.2f GB", bytes / 1_073_741_824.0)
    bytes >= 1_048_576L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)
    bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
