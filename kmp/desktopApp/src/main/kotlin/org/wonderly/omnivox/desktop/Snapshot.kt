package org.wonderly.omnivox.desktop

// Renders the app offscreen to a PNG at a given window size (dp), to check
// layouts without a screen: ./gradlew :desktopApp:snapshot -Psize=400x800 -Pout=/tmp/a.png

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import org.jetbrains.skia.EncodedImageFormat
import org.wonderly.omnivox.ui.App
import java.io.File

fun main(args: Array<String>) {
    val w = args[0].toInt(); val h = args[1].toInt()
    ImageComposeScene(w * 2, h * 2, Density(2f)) { App() }.use { scene ->
        scene.render(0)
        val img = scene.render(1_000_000_000L)
        File(args[2]).writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }
    System.exit(0)
}
