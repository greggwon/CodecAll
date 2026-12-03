package org.wonderly.omnivox

import androidx.compose.ui.graphics.toComposeImageBitmap

import java.util.prefs.Preferences
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine

private val PCM8K = AudioFormat(8000f, 16, 1, true, false)

actual class AudioSink actual constructor() {
    private var line: SourceDataLine? = null

    actual fun open(): String? = try {
        line = AudioSystem.getSourceDataLine(PCM8K).apply {
            open(PCM8K, 8000 * 2 / 5) // 200 ms
            start()
        }
        null
    } catch (e: LineUnavailableException) {
        "No audio output: ${e.message}"
    }

    actual fun write(pcm: ShortArray) {
        val raw = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            raw[2 * i] = pcm[i].toByte()
            raw[2 * i + 1] = (pcm[i].toInt() shr 8).toByte()
        }
        line?.write(raw, 0, raw.size)
    }

    actual fun close() {
        line?.apply { stop(); flush(); close() }
        line = null
    }
}

actual class AudioSource actual constructor() {
    @Volatile private var line: TargetDataLine? = null
    private var raw = ByteArray(0)

    actual fun open(frameSamples: Int): String? = try {
        raw = ByteArray(frameSamples * 2)
        line = AudioSystem.getTargetDataLine(PCM8K).apply {
            open(PCM8K, frameSamples * 2 * 8)
            start()
        }
        null
    } catch (e: Exception) {
        "Could not start the microphone: ${e.message}"
    }

    actual fun read(pcm: ShortArray): Boolean {
        val l = line ?: return false
        var got = 0
        while (got < raw.size) {
            val n = l.read(raw, got, raw.size - got)
            if (n <= 0) return false
            got += n
        }
        for (i in pcm.indices) pcm[i] = ((raw[2 * i].toInt() and 0xFF) or (raw[2 * i + 1].toInt() shl 8)).toShort()
        return true
    }

    actual fun close() {
        line?.apply { stop(); close() }
        line = null
    }
}

actual object Store {
    private val prefs = Preferences.userRoot().node("org/wonderly/omnivox").also { p ->
        // Settings saved before the app was named Omnivox.
        val old = "org/wonderly/codecall"
        if (p.keys().isEmpty() && Preferences.userRoot().nodeExists(old)) {
            val o = Preferences.userRoot().node(old)
            for (k in o.keys()) p.put(k, o.get(k, ""))
            p.flush()
            o.removeNode()
        }
    }

    actual fun get(key: String): String? = prefs.get(key, null)

    actual fun put(key: String, value: String?) {
        if (value == null) prefs.remove(key) else prefs.put(key, value)
        prefs.flush()
    }
}

actual object Secrets {
    private const val SERVICE = "Omnivox"
    private val keyring: com.github.javakeyring.Keyring? = try {
        com.github.javakeyring.Keyring.create()
    } catch (e: Throwable) {
        println("no password store: ${e.message}")
        null
    }

    actual val available get() = keyring != null

    actual fun get(account: String): String? = try {
        keyring?.getPassword(SERVICE, account)
    } catch (e: Exception) {
        null // not stored
    }

    actual fun put(account: String, secret: String?) {
        val k = keyring ?: return
        try {
            if (secret == null) k.deletePassword(SERVICE, account) else k.setPassword(SERVICE, account, secret)
        } catch (e: Exception) {
            if (secret != null) println("password not saved: ${e.message}")
        }
    }
}

actual fun decodeImage(data: ByteArray): androidx.compose.ui.graphics.ImageBitmap? = try {
    run {
        val img = org.jetbrains.skia.Image.makeFromEncoded(data)
        img.toComposeImageBitmap()
    }
} catch (e: Exception) {
    null
}
