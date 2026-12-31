package org.wonderly.omnivox.desktop

// Screenshots for the web page (docs/site): listens (never transmits) to a
// busy channel until stations have been heard, then renders the real screens
// offscreen to PNGs. ./gradlew :desktopApp:screenshots -Pout=dir

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import org.jetbrains.skia.EncodedImageFormat
import org.wonderly.omnivox.AppState
import org.wonderly.omnivox.Channel
import org.wonderly.omnivox.Settings
import org.wonderly.omnivox.Talker
import org.wonderly.omnivox.ui.App
import org.wonderly.omnivox.ui.ChannelList
import org.wonderly.omnivox.ui.ChannelScreen
import org.wonderly.omnivox.ui.OmnivoxTheme
import org.wonderly.omnivox.ui.StationCard
import java.io.File
import javax.swing.SwingUtilities

private fun <T> edt(f: () -> T): T {
    var r: T? = null
    SwingUtilities.invokeAndWait { r = f() }
    @Suppress("UNCHECKED_CAST")
    return r as T
}

private fun shoot(file: File, w: Int, h: Int, content: @Composable () -> Unit) {
    val scene = edt { ImageComposeScene(w * 2, h * 2, Density(2f)) { content() } }
    // Frames at real time for a few seconds, as on a screen: the level graph
    // fills one sample per 20 ms, and photos and timers settle.
    val start = System.nanoTime()
    var t = 0L
    while (t < 4_000_000_000L) {
        t = System.nanoTime() - start
        edt { scene.render(t) }
        Thread.sleep(16)
    }
    val img = edt { scene.render(t) }
    file.writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    edt { scene.close() }
    println("wrote $file")
}

@Composable
private fun Phone(content: @Composable () -> Unit) = OmnivoxTheme {
    Box(Modifier.fillMaxSize()) { content() }
}

fun main(args: Array<String>) {
    val out = File(args.getOrElse(0) { "build/screenshots" }).apply { mkdirs() }
    val waitMinutes = args.getOrElse(1) { "6" }.toLong()
    val wasMuted = Settings.muted
    // Listen silently while waiting for traffic.
    edt { Settings.muted = true }
    val state = edt { AppState() }
    // Busy reflectors that need no password, busiest first.
    val names = listOf("YSF US-KCWide", "P25 10200", "P25 31313", "NXDN 31313")
    // A BrandMeister talkgroup instead (third argument, e.g. 91), with the
    // DMR ID and hotspot password the DMR channels already use.
    val tg = args.getOrNull(2)?.toLongOrNull()
    val candidates = if (tg != null) {
        val bm = Channel.presets.first { it.first.startsWith("DMR BrandMeister TG") }.second
        listOf(bm.copy(talkgroup = tg, title = if (tg == 91L) "Worldwide" else "TG $tg"))
    } else names.map { n -> Channel.presets.first { it.first.startsWith(n) }.second }
        .map { p -> state.channels.firstOrNull { it.protocol == p.protocol && it.id == p.id } ?: p }
    var chosen: Channel? = null
    try {
        for (c in candidates) {
            println("listening to ${c.protocol} ${c.id} ${c.title}")
            edt { state.selected = c; state.connect(c) }
            val until = System.currentTimeMillis() + waitMinutes * 60_000
            while (System.currentTimeMillis() < until) {
                Thread.sleep(2000)
                val (heard, talking) = edt { (state.session?.lastHeard?.size ?: 0) to (state.session?.talker != null) }
                if (heard >= 5 && talking) break
            }
            val heard = edt { state.session?.lastHeard?.size ?: 0 }
            println("heard $heard stations")
            if (heard >= 3) { chosen = c; break }
            edt { state.disconnect() }
        }
        val c = chosen ?: error("no channel had traffic; try again later")
        // Wait for a station to be talking at the moment of the shots.
        val until = System.currentTimeMillis() + waitMinutes * 60_000
        // Wait for a station a few seconds into a real transmission (not a kerchunk).
        while (System.currentTimeMillis() < until && edt { (state.session?.talker?.seconds ?: 0) < 3 }) Thread.sleep(300)
        edt { Settings.muted = wasMuted }
        val session = edt { state.session!! }

        shoot(File(out, "desktop.png"), 1100, 720) { App(state) }
        shoot(File(out, "phone-channel.png"), 400, 860) {
            Phone { ChannelScreen(state, c, Modifier.fillMaxSize(), onBack = {}, onEdit = {}, onSettings = {}) }
        }
        shoot(File(out, "phone-list.png"), 400, 860) {
            Phone { ChannelList(state, Modifier.fillMaxSize(), onOpen = {}, onAdd = {}, onSettings = {}) }
        }
        // The card shows our own station, not someone else's photo.
        val me = edt { Talker(state.station.callsign, 0, "").also { it.lookUpQrz() } }
        shoot(File(out, "phone-station.png"), 400, 860) { Phone { StationCard(me, session) {} } }
    } finally {
        edt { state.disconnect(); Settings.muted = wasMuted }
    }
    System.exit(0)
}
