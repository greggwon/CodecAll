package org.wonderly.omnivox

import androidx.compose.ui.window.ComposeUIViewController
import org.wonderly.omnivox.ui.App
import platform.UIKit.UIViewController

/** The Omnivox screens for the SwiftUI app (Omnivox/ at the repository root). */
fun MainViewController(): UIViewController {
    MicPermission.granted = { IosAudioSession.micGranted() }
    MicPermission.request = { IosAudioSession.requestMic() }
    return ComposeUIViewController { App() }
}
