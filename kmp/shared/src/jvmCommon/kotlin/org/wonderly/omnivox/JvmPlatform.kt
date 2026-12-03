package org.wonderly.omnivox

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import org.wonderly.vocals.Vocals

// Android and desktop: both JVMs, so sockets, HTTP, the clock and the
// codecs (the JNI binding, java/src) are the same code.

actual class UdpSocket actual constructor() {
    @Volatile private var socket: DatagramSocket? = null

    actual fun connect(host: String, port: Int, localPort: Int) {
        val a = InetSocketAddress(host, port)
        if (a.isUnresolved) throw IllegalStateException("Cannot find $host")
        val s = DatagramSocket(null)
        try {
            s.reuseAddress = true
            s.bind(InetSocketAddress(localPort))
        } catch (e: java.net.SocketException) {
            s.close()
            throw IllegalStateException("UDP $localPort: ${e.message}")
        }
        s.connect(a)
        socket = s
    }

    actual fun send(b: ByteArray) {
        socket?.send(DatagramPacket(b, b.size))
    }

    actual fun receive(buf: ByteArray): Int {
        val p = DatagramPacket(buf, buf.size)
        (socket ?: throw IllegalStateException("not connected")).receive(p)
        return p.length
    }

    actual fun close() {
        socket?.close()
    }
}

actual object Codecs {
    actual fun modes(): List<String> = Vocals.NATIVE.modes()

    actual fun decoder(mode: String): VoiceDecoder? {
        val d = Vocals.NATIVE.decoder(mode) ?: return null
        return object : VoiceDecoder {
            override val frameSamples = d.frameSamples()
            override fun decode(bits: ByteArray, pcm: ShortArray) = d.decode(bits, pcm, 0)
            override fun close() = d.close()
        }
    }

    actual fun encoder(mode: String): VoiceEncoder? {
        val e = Vocals.NATIVE.encoder(mode) ?: return null
        return object : VoiceEncoder {
            override val frameSamples = e.frameSamples()
            override val frameBits = e.frameBits()
            override fun encode(pcm: ShortArray, bits: ByteArray) = e.encode(pcm, 0, bits)
            override fun close() = e.close()
        }
    }
}

actual fun httpGet(url: String): String? = try {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 10_000
    c.readTimeout = 15_000
    c.setRequestProperty("User-Agent", "Omnivox")
    if (c.responseCode == 200) c.inputStream.use { it.readBytes().decodeToString() } else null
} catch (e: Exception) {
    null
}

actual fun tcpExchange(host: String, port: Int, request: ByteArray, connectTimeoutMs: Int, readTimeoutMs: Int): TcpReply {
    java.net.Socket().use { s ->
        s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        s.soTimeout = readTimeoutMs
        val used = s.inetAddress.hostAddress
        s.getOutputStream().apply { write(request); flush() }
        val reply = java.io.ByteArrayOutputStream()
        val buf = ByteArray(65536)
        try {
            val input = s.getInputStream()
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                reply.write(buf, 0, n)
            }
        } catch (e: java.io.IOException) {
            if (reply.size() == 0) throw e
        }
        return TcpReply(reply.toByteArray(), used)
    }
}

actual fun inflate(data: ByteArray, offset: Int, length: Int, maxOut: Int): ByteArray? {
    val inf = java.util.zip.Inflater()
    return try {
        inf.setInput(data, offset, length)
        val out = ByteArray(maxOut)
        val n = inf.inflate(out)
        out.copyOf(n)
    } catch (e: java.util.zip.DataFormatException) {
        null
    } finally {
        inf.end()
    }
}

actual fun localNow(): LocalNow {
    val t = java.time.LocalDateTime.now()
    return LocalNow(t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second)
}

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss")

actual fun clockTime(): String = LocalTime.now().format(CLOCK)

actual fun httpRequest(url: String, form: String?): HttpReply? = try {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 10_000
    c.readTimeout = 20_000
    c.instanceFollowRedirects = true
    c.setRequestProperty("User-Agent", "Omnivox")
    if (form != null) {
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        c.outputStream.use { it.write(form.encodeToByteArray()) }
    }
    val code = c.responseCode
    val body = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
    HttpReply(code, body)
} catch (e: Exception) {
    null
}

actual object CacheFiles {
    /** Set by Android at start (Context.cacheDir); desktop uses the OS's per-user cache folder. */
    var root: java.io.File? = null

    private fun dir(): java.io.File {
        root?.let { return it }
        val home = System.getProperty("user.home") ?: "."
        val os = (System.getProperty("os.name") ?: "").lowercase()
        val d = when {
            os.contains("mac") -> java.io.File(home, "Library/Caches/Omnivox")
            os.contains("win") -> java.io.File(System.getenv("LOCALAPPDATA") ?: home, "Omnivox/Cache")
            else -> java.io.File(System.getenv("XDG_CACHE_HOME") ?: "$home/.cache", "omnivox")
        }
        root = d
        return d
    }

    actual fun read(name: String): ByteArray? = try {
        java.io.File(dir(), name).takeIf { it.isFile }?.readBytes()
    } catch (e: Exception) {
        null
    }

    actual fun write(name: String, data: ByteArray) {
        try {
            val f = java.io.File(dir(), name)
            f.parentFile?.mkdirs()
            val tmp = java.io.File(f.parentFile, f.name + ".part")
            tmp.writeBytes(data)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (e: Exception) {
        }
    }
}

actual fun utcNow(): LocalNow {
    val t = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)
    return LocalNow(t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second)
}
