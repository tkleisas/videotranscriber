package com.tkleisas.videotranscriber.app

import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

fun main() = application {
    val windowState = rememberWindowState(width = 1080.dp, height = 880.dp)
    val platform = remember { DesktopPlatform() }
    Window(
        onCloseRequest = ::exitApplication,
        title = "VideoTranscriber ${BuildInfo.version}",
        state = windowState,
    ) {
        VideoTranscriberApp(platform)
    }
}
