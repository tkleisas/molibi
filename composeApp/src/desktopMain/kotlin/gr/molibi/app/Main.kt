package gr.molibi.app

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import gr.molibi.core.VersionDisplay

fun main() = application {
    val windowState = rememberWindowState(width = 980.dp, height = 780.dp)
    val platform = remember { DesktopPlatform() }
    Window(
        onCloseRequest = ::exitApplication,
        title = VersionDisplay.format(BuildInfo.version, BuildInfo.shortHash),
        state = windowState,
    ) {
        SideEffect {
            platform.onToggleFullscreen = {
                windowState.placement =
                    if (windowState.placement == WindowPlacement.Fullscreen) WindowPlacement.Floating
                    else WindowPlacement.Fullscreen
            }
        }
        DisposableEffect(Unit) { onDispose { platform.close() } }
        MolibiApp(platform)
    }
}
