package org.wonderly.omnivox

import androidx.compose.ui.window.ComposeUIViewController
import androidx.compose.ui.unit.dp
import org.wonderly.omnivox.ui.App
import org.wonderly.omnivox.ui.topEndReserve
import platform.UIKit.UIDevice
import platform.UIKit.UIUserInterfaceIdiomPhone
import platform.UIKit.UIViewController

/** The Omnivox screens for the SwiftUI app (Omnivox/ at the repository root). */
fun MainViewController(): UIViewController {
    MicPermission.granted = { IosAudioSession.micGranted() }
    MicPermission.request = { IosAudioSession.requestMic() }
    // iPhones show things at the top right over the app; keep the top section clear of them.
    if (UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPhone) topEndReserve = 60.dp
    return ComposeUIViewController { App() }
}
