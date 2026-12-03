package org.wonderly.omnivox

/*
 * What each platform supplies (androidMain, desktopMain, jvmCommon, iosMain):
 * sockets, the vocals codecs, audio, HTTP, settings storage and the clock.
 * Everything else is common code.
 */

/** A UDP socket connected to one host. connect, send and receive block: call them off the main thread. */
expect class UdpSocket() {
    /**
     * Looks host up and connects; throws with a message the user can read.
     * localPort 0 takes any; EchoLink binds 5198/5199 (address reuse on).
     */
    fun connect(host: String, port: Int, localPort: Int = 0)
    fun send(b: ByteArray)
    /** The next datagram into buf: its length. Throws once closed. */
    fun receive(buf: ByteArray): Int
    fun close()
}

/** A vocals decoder: one bit per byte in, 8 kHz PCM out. */
interface VoiceDecoder {
    val frameSamples: Int
    /** The bit errors corrected, or -1 if the frame was concealed. */
    fun decode(bits: ByteArray, pcm: ShortArray): Int
    fun close()
}

/** A vocals encoder: 8 kHz PCM in, one bit per byte out. */
interface VoiceEncoder {
    val frameSamples: Int
    val frameBits: Int
    fun encode(pcm: ShortArray, bits: ByteArray)
    fun close()
}

/** The vocals C library. */
expect object Codecs {
    /** The modes this build has ("imbe", "dstar", "gsm", "hr", ...). */
    fun modes(): List<String>
    fun decoder(mode: String): VoiceDecoder?
    fun encoder(mode: String): VoiceEncoder?
}

/** The speaker: 8 kHz mono 16-bit PCM. write blocks while the device buffer is full. */
expect class AudioSink() {
    /** Null when open, else why not. */
    fun open(): String?
    fun write(pcm: ShortArray)
    fun close()
}

/** The microphone: 8 kHz mono 16-bit PCM. read blocks until a whole frame is in. */
expect class AudioSource() {
    /** Null when open, else why not. */
    fun open(frameSamples: Int): String?
    /** Fills pcm; false once closed or failed. */
    fun read(pcm: ShortArray): Boolean
    fun close()
}

/**
 * Microphone permission, where the platform asks for it (Android). The
 * app sets these at start; elsewhere the system asks on first use.
 */
object MicPermission {
    var granted: () -> Boolean = { true }
    /** Asks the user; the answer arrives through granted later. */
    var request: () -> Unit = {}
}

/** What tcpExchange got back, and the address it reached. */
class TcpReply(val data: ByteArray, val address: String)

/**
 * One request per TCP connection (EchoLink directory, DPlus auth): connect,
 * send request, read until the server closes or readTimeoutMs passes with
 * nothing. Blocking; throws when it cannot connect, or times out with
 * nothing read.
 */
expect fun tcpExchange(host: String, port: Int, request: ByteArray, connectTimeoutMs: Int, readTimeoutMs: Int): TcpReply

/** zlib (RFC 1950) data inflated; at most maxOut bytes, or null if it is not zlib. */
expect fun inflate(data: ByteArray, offset: Int, length: Int, maxOut: Int): ByteArray?

/** The local date and time, for protocols that send them. month 1-12. */
class LocalNow(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int, val second: Int)

expect fun localNow(): LocalNow

/** GET url: the body, or null on any failure (blocking; call off the main thread). */
expect fun httpGet(url: String): String?

/** Small persistent settings. */
expect object Store {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

/**
 * Passwords, in the system's secure store (Keychain, Credential Manager,
 * Secret Service, Android Keystore), never in Store. available is false
 * where there is none; passwords are then kept for the run only.
 */
expect object Secrets {
    val available: Boolean
    fun get(account: String): String?
    fun put(account: String, secret: String?)
}

/** The local time, "HH:mm:ss". */
expect fun clockTime(): String

/** An HTTP answer: the status code and the body, whatever the status. */
class HttpReply(val status: Int, val body: ByteArray) {
    val text: String get() = body.decodeToString()
}

/**
 * GET [url], or POST [form] (application/x-www-form-urlencoded) when it is
 * given, so secrets travel in the body rather than in the URL. Null if the
 * server could not be reached. Blocking: call on Dispatchers.IO.
 */
expect fun httpRequest(url: String, form: String? = null): HttpReply?

/** Files in the app's cache folder (the OS may clear it). Blocking. */
expect object CacheFiles {
    fun read(name: String): ByteArray?
    fun write(name: String, data: ByteArray)
}

/** The time now in UTC, for logbook records. */
expect fun utcNow(): LocalNow

/** A PNG/JPEG/GIF/WebP image, or null if it cannot be decoded. */
expect fun decodeImage(data: ByteArray): androidx.compose.ui.graphics.ImageBitmap?
