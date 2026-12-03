package org.wonderly.omnivox.net

/**
 * A frame engine turns one network's radio frames, as a Link delivers
 * them, into vocoder frames (one bit per byte, transmission order) for
 * the vocals decoder, and the reverse for TX.
 */
interface FrameEngine {
    /** A radio frame to send; info carries transport-specific flags. */
    class RadioFrame(val bytes: ByteArray, val info: Int)

    /** The vocals mode of the vocoder frames ("imbe", "hr", ...). */
    val vocoder: String

    /** Radio frames the engine could not use. */
    val rejected: Int

    /** One radio frame in; zero or more vocoder frames out. */
    fun process(frame: ByteArray, info: Int): List<ByteArray>

    val canTransmit: Boolean get() = false

    /** Why canTransmit is false when the network can transmit (a missing setting); null if it cannot. */
    val txNeeds: String? get() = null

    /** Shown with the channel when voice cannot (yet) be played faithfully; null otherwise. */
    val note: String? get() = null

    /** Frames to send when PTT is pressed (e.g. a header). */
    fun begin(callsign: String, id: Long): List<RadioFrame> = emptyList()

    /** One vocoder frame in; zero or more radio frames out. */
    fun encode(vocoderFrame: ByteArray): List<RadioFrame> = emptyList()

    /** Frames to send when PTT is released. */
    fun end(): List<RadioFrame> = emptyList()

    companion object {
        /** bytes*8 bits, most significant first, from b[off]. */
        fun unpack(b: ByteArray, off: Int, bytes: Int): ByteArray =
            ByteArray(bytes * 8) { i -> (b[off + i / 8].toInt() shr (7 - i % 8) and 1).toByte() }

        /** One bit per byte to bytes, most significant first. */
        fun pack(bits: ByteArray): ByteArray {
            val out = ByteArray((bits.size + 7) / 8)
            for (i in bits.indices) {
                out[i / 8] = (out[i / 8].toInt() or ((bits[i].toInt() and 1) shl (7 - i % 8))).toByte()
            }
            return out
        }
    }
}
