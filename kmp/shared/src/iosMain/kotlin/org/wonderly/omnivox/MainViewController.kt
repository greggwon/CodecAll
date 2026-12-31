package org.wonderly.omnivox

import androidx.compose.ui.window.ComposeUIViewController
import androidx.compose.ui.unit.dp
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import org.wonderly.omnivox.ui.App
import org.wonderly.omnivox.ui.topEndReserve
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIViewController
import platform.posix.uname
import platform.posix.utsname

/**
 * Phones that show a bar at the top right over the app, which iOS doesn't
 * report as part of the safe area: the iPhone Duo (iPhone19,4).
 */
private val topRightBarModels = setOf("iPhone19,4")

/** The Omnivox screens for the SwiftUI app (Omnivox/ at the repository root). */
fun MainViewController(): UIViewController {
    start()
    // Keep the top section clear of that bar, only on those phones.
    if (modelIdentifier() in topRightBarModels) topEndReserve = 60.dp
    return ComposeUIViewController { App() }
}

/**
 * What the app needs before its model is used, by the phone's screen or by
 * CarPlay (which can start the app without it). Main thread; once is enough,
 * more is harmless.
 */
fun start() {
    MicPermission.granted = { IosAudioSession.micGranted() }
    MicPermission.request = { IosAudioSession.requestMic() }
}

/**
 * The hardware model, such as "iPhone19,4". In the simulator, uname gives
 * the Mac's architecture, so it comes from the simulated device instead.
 */
@OptIn(ExperimentalForeignApi::class)
private fun modelIdentifier(): String {
    NSProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"]?.let { return it as String }
    return memScoped {
        val u = alloc<utsname>()
        if (uname(u.ptr) == 0) u.machine.toKString() else ""
    }
}
