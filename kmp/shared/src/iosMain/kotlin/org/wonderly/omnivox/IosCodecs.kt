@file:OptIn(ExperimentalForeignApi::class)

package org.wonderly.omnivox

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import cnames.structs.voc_dec
import org.wonderly.vocals.c.voc_dec_frame_samples
import org.wonderly.vocals.c.voc_dec_free
import org.wonderly.vocals.c.voc_dec_new
import org.wonderly.vocals.c.voc_decode
import cnames.structs.voc_enc
import org.wonderly.vocals.c.voc_enc_frame_bits
import org.wonderly.vocals.c.voc_enc_frame_samples
import org.wonderly.vocals.c.voc_enc_free
import org.wonderly.vocals.c.voc_enc_new
import org.wonderly.vocals.c.voc_encode
import org.wonderly.vocals.c.voc_mode
import org.wonderly.vocals.c.voc_mode_name

/** iOS: the vocals C library, linked in through cinterop. */
actual object Codecs {
    private fun mode(name: String) = voc_mode.entries.firstOrNull { it != voc_mode.VOC_MODE_COUNT && voc_mode_name(it)?.toKString() == name }

    actual fun modes(): List<String> = voc_mode.entries.filter { it != voc_mode.VOC_MODE_COUNT }.mapNotNull { m ->
        voc_enc_new(m)?.let {
            voc_enc_free(it)
            voc_mode_name(m)?.toKString()
        }
    }

    actual fun decoder(mode: String): VoiceDecoder? {
        val d = voc_dec_new(mode(mode) ?: return null) ?: return null
        return Decoder(d)
    }

    actual fun encoder(mode: String): VoiceEncoder? {
        val e = voc_enc_new(mode(mode) ?: return null) ?: return null
        return Encoder(e)
    }

    private class Decoder(private var d: CPointer<voc_dec>?) : VoiceDecoder {
        override val frameSamples = voc_dec_frame_samples(d)

        override fun decode(bits: ByteArray, pcm: ShortArray): Int =
            bits.usePinned { b -> pcm.usePinned { p -> voc_decode(d, b.addressOf(0).reinterpret(), p.addressOf(0)) } }

        override fun close() {
            voc_dec_free(d)
            d = null
        }
    }

    private class Encoder(private var e: CPointer<voc_enc>?) : VoiceEncoder {
        override val frameSamples = voc_enc_frame_samples(e)
        override val frameBits = voc_enc_frame_bits(e)

        override fun encode(pcm: ShortArray, bits: ByteArray) {
            pcm.usePinned { p -> bits.usePinned { b -> voc_encode(e, p.addressOf(0), b.addressOf(0).reinterpret()) } }
        }

        override fun close() {
            voc_enc_free(e)
            e = null
        }
    }
}
