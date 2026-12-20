package org.wonderly.omnivox

import androidx.compose.ui.graphics.asImageBitmap

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.AudioTrack

actual class AudioSink actual constructor() {
    private var track: AudioTrack? = null

    actual fun open(): String? {
        val format = AudioFormat.Builder()
            .setSampleRate(8000)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val min = AudioTrack.getMinBufferSize(8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(min, 8000 * 2 / 5)) // 200 ms
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track?.state != AudioTrack.STATE_INITIALIZED) {
            track = null
            return "No audio output"
        }
        track?.play()
        return null
    }

    actual fun write(pcm: ShortArray) {
        track?.write(pcm, 0, pcm.size)
    }

    actual fun close() {
        track?.apply { stop(); release() }
        track = null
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

    /** MainActivity calls this before the UI starts. */
    fun init(context: Context) {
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
