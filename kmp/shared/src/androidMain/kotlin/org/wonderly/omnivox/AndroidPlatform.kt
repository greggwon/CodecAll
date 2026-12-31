package org.wonderly.omnivox

import androidx.compose.ui.graphics.asImageBitmap

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.AudioTrack

/**
 * The audio focus for the playing channel, as a media app must hold it:
 * Android Auto plays the phone's audio in the car only while an app on the
 * phone holds the focus. When the car takes it back (its own radio, a
 * call, the Assistant, or Android Auto connecting after we started
 * playing, 2026-12-22), the channel keeps running and the car is silent.
 * A connected channel is one the operator wants to hear (CarPlay just
 * plays it), so the next station to talk asks for the focus again
 * (spoke()); so does play. A loss that ends by itself (a call, the
 * Assistant: LOSS_TRANSIENT) is waited out, not fought.
 */
object AudioFocus {
    @Volatile var held = false
        private set
    /** When the focus last changed hands (uptime ms): the car connecting or dropping moves it. */
    @Volatile var changedAt = 0L
        private set
    /** Lost for good (not for a moment): the next talker asks again. */
    @Volatile private var taken = false
    @Volatile private var request: AudioFocusRequest? = null
    /** Called (on a binder thread) whenever held changes. */
    @Volatile var onChange: (() -> Unit)? = null

    private fun set(now: Boolean, why: String) {
        if (held == now) return
        held = now
        println("audio: focus ${if (now) "held" else "lost"} ($why)")
        onChange?.invoke()
    }

    fun claim(attributes: AudioAttributes) {
        val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change ->
                changedAt = android.os.SystemClock.uptimeMillis()
                when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> { taken = false; set(true, "given back") }
                    AudioManager.AUDIOFOCUS_LOSS -> { taken = true; set(false, "taken") }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> set(false, "taken for a moment")
                    // CAN_DUCK: the system lowers us; we keep playing.
                }
            }
            .build()
        request = r
        taken = false
        ask(r)
    }

    /** A station started talking: take the car's audio back if it was taken for good. */
    fun spoke() {
        if (!taken || held) return
        val r = request ?: return
        println("audio: a station is talking; asking for the focus back")
        if (ask(r)) taken = false
    }

    /** Ask again for the open channel's focus. False when nothing is open or it was refused. */
    fun reclaim(): Boolean {
        val r = request ?: return false
        return ask(r)
    }

    private fun ask(r: AudioFocusRequest): Boolean {
        val am = Store.context?.getSystemService(AudioManager::class.java) ?: return false
        val granted = am.requestAudioFocus(r) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) taken = false
        set(granted, if (granted) "asked" else "refused")
        return granted
    }

    fun release() {
        val r = request ?: return
        request = null
        taken = false
        Store.context?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(r)
        set(false, "channel closed")
    }
}

actual class AudioSink actual constructor() {
    private var track: AudioTrack? = null

    actual fun open(): String? {
        val format = AudioFormat.Builder()
            .setSampleRate(8000)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val min = AudioTrack.getMinBufferSize(8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(min, 8000 * 2 / 5)) // 200 ms
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track?.state != AudioTrack.STATE_INITIALIZED) {
            track = null
            return "No audio output"
        }
        AudioFocus.claim(attributes)
        track?.play()
        return null
    }

    /** When the last write ended (ms, uptime): a gap over SPURT_GAP_MS starts a new talker. */
    private var lastWrite = 0L

    actual fun write(pcm: ShortArray) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastWrite > SPURT_GAP_MS) AudioFocus.spoke()
        track?.write(pcm, 0, pcm.size) // blocks while the track's buffer is full
        lastWrite = android.os.SystemClock.uptimeMillis()
    }

    private companion object {
        const val SPURT_GAP_MS = 1000L
    }

    actual fun close() {
        track?.apply { stop(); release() }
        track = null
        AudioFocus.release()
    }
}

actual class AudioSource actual constructor() {
    @Volatile private var record: AudioRecord? = null

    @android.annotation.SuppressLint("MissingPermission") // MicPermission is checked before transmitting
    actual fun open(frameSamples: Int): String? {
        val min = AudioRecord.getMinBufferSize(8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = try {
            // VOICE_RECOGNITION: the microphone without the phone's call
            // processing. VOICE_COMMUNICATION's noise suppression gated soft
            // syllables away on the UNIWA F400 (2026-12-20), and its AGC
            // fought ours (MicAgc).
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 8000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, frameSamples * 2 * 8))
        } catch (e: Exception) {
            return "Could not start the microphone: ${e.message}"
        }
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            return "Could not start the microphone"
        }
        noProcessing(r.audioSessionId)
        r.startRecording()
        record = r
        return null
    }

    /** Turns off any noise suppressor, AGC or echo canceller the phone attached anyway. */
    private fun noProcessing(session: Int) {
        try {
            if (android.media.audiofx.NoiseSuppressor.isAvailable())
                android.media.audiofx.NoiseSuppressor.create(session)?.enabled = false
            if (android.media.audiofx.AutomaticGainControl.isAvailable())
                android.media.audiofx.AutomaticGainControl.create(session)?.enabled = false
            if (android.media.audiofx.AcousticEchoCanceler.isAvailable())
                android.media.audiofx.AcousticEchoCanceler.create(session)?.enabled = false
        } catch (_: Exception) {
            // Effects the phone does not offer: nothing to turn off.
        }
    }

    actual fun read(pcm: ShortArray): Boolean {
        val r = record ?: return false
        var got = 0
        while (got < pcm.size) {
            val n = r.read(pcm, got, pcm.size - got)
            if (n <= 0) return false
            got += n
        }
        return true
    }

    actual fun close() {
        record?.apply { stop(); release() }
        record = null
    }
}

actual object Store {
    private var prefs: SharedPreferences? = null

    /** The application context, from init; for system services. */
    var context: Context? = null
        private set

    /**
     * MainActivity calls this before the UI starts, and CarService when
     * Android Auto starts the app without it; once is enough.
     */
    fun init(context: Context) {
        if (this.context != null) return
        this.context = context.applicationContext
        prefs = context.applicationContext.getSharedPreferences("omnivox", Context.MODE_PRIVATE)
        Secrets.prefs = context.applicationContext.getSharedPreferences("omnivox.secrets", Context.MODE_PRIVATE)
        CacheFiles.root = java.io.File(context.applicationContext.cacheDir, "omnivox")
    }

    actual fun get(key: String): String? = prefs?.getString(key, null)

    actual fun put(key: String, value: String?) {
        prefs?.edit()?.apply { if (value == null) remove(key) else putString(key, value) }?.apply()
    }
}

/**
 * Passwords encrypted with an AES-GCM key that lives in the Android
 * Keystore (it never leaves it); the ciphertext is kept in its own
 * preferences file.
 */
actual object Secrets {
    internal var prefs: SharedPreferences? = null
    private const val ALIAS = "omnivox.passwords"

    actual val available get() = prefs != null

    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        val gen = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    actual fun get(account: String): String? {
        val stored = prefs?.getString(account, null) ?: return null
        return try {
            val raw = android.util.Base64.decode(stored, android.util.Base64.NO_WRAP)
            val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            c.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, raw, 0, 12))
            c.doFinal(raw, 12, raw.size - 12).decodeToString()
        } catch (e: Exception) {
            null
        }
    }

    actual fun put(account: String, secret: String?) {
        val p = prefs ?: return
        if (secret == null) {
            p.edit().remove(account).apply()
            return
        }
        try {
            val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
            val out = c.iv + c.doFinal(secret.encodeToByteArray())
            p.edit().putString(account, android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP)).apply()
        } catch (e: Exception) {
            println("password not saved: ${e.message}")
        }
    }
}

actual fun decodeImage(data: ByteArray): androidx.compose.ui.graphics.ImageBitmap? =
    android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap()
