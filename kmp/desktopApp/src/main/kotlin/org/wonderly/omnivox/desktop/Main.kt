package org.wonderly.omnivox.desktop

import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import org.wonderly.omnivox.AppState
import org.wonderly.omnivox.ui.App
import org.wonderly.omnivox.ui.desktopKeys

fun main() = application {
    val state = remember { AppState() }
    desktopKeys = true
    Window(
        onCloseRequest = {
            state.shutdown()
            exitApplication()
        },
        title = "Omnivox",
        state = rememberWindowState(width = 1000.dp, height = 720.dp),
        // Releasing space always ends a transmission, before any focused
        // control (a button the mouse last clicked) can take the key-up.
        onPreviewKeyEvent = { e ->
            val s = state.session
            if (e.key == Key.Spacebar && e.type == KeyEventType.KeyUp && s != null && s.transmitting) {
                s.stopTransmit()
                true
            } else false
        },
        // Hold the space bar to talk (text fields take their own spaces first).
        onKeyEvent = { e ->
            if (e.key != Key.Spacebar) return@Window false
            val s = state.session ?: return@Window false
            when (e.type) {
                KeyEventType.KeyDown -> s.startTransmit()
                KeyEventType.KeyUp -> s.stopTransmit()
            }
            true
        },
    ) {
        // Switching to another window would never deliver the key-up.
        DisposableEffect(window) {
            val l = object : java.awt.event.WindowFocusListener {
                override fun windowGainedFocus(e: java.awt.event.WindowEvent) {}
                override fun windowLostFocus(e: java.awt.event.WindowEvent) {
                    state.session?.stopTransmit()
                }
            }
            window.addWindowFocusListener(l)
            onDispose { window.removeWindowFocusListener(l) }
        }
        App(state)
    }
}
