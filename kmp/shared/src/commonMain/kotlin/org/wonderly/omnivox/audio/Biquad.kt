package org.wonderly.omnivox.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Second-order IIR section (RBJ audio-EQ cookbook), direct form I. */
class Biquad private constructor(b0: Double, b1: Double, b2: Double, a1: Double, a2: Double) {
    private val b0 = b0.toFloat()
    private val b1 = b1.toFloat()
    private val b2 = b2.toFloat()
    private val a1 = a1.toFloat()
    private val a2 = a2.toFloat()
    private var x1 = 0f
    private var x2 = 0f
    private var y1 = 0f
    private var y2 = 0f

    fun process(x: Float): Float {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x
        y2 = y1; y1 = y
        return y
    }

    companion object {
        /** High-pass, -3 dB at f0 for Q = 1/sqrt 2; two sections with Q 0.5412 and 1.3066 make a 4th-order Butterworth. */
        fun highPass(f0: Double, q: Double, fs: Double): Biquad {
            val w = 2 * PI * f0 / fs
            val c = cos(w)
            val alpha = sin(w) / (2 * q)
            val a0 = 1 + alpha
            return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
        }

        /** Low-pass, the same way. */
        fun lowPass(f0: Double, q: Double, fs: Double): Biquad {
            val w = 2 * PI * f0 / fs
            val c = cos(w)
            val alpha = sin(w) / (2 * q)
            val a0 = 1 + alpha
            return Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
        }

        /** Peaking EQ: gainDB at f0, bandwidth set by q. */
        fun peaking(f0: Double, gainDB: Double, q: Double, fs: Double): Biquad {
            val a = 10.0.pow(gainDB / 40)
            val w = 2 * PI * f0 / fs
            val c = cos(w)
            val alpha = sin(w) / (2 * q)
            val a0 = 1 + alpha / a
            return Biquad((1 + alpha * a) / a0, -2 * c / a0, (1 - alpha * a) / a0, -2 * c / a0, (1 - alpha / a) / a0)
        }

        /** Low shelf: gainDB below f0 (its midpoint), slope 1. */
        fun lowShelf(f0: Double, gainDB: Double, fs: Double): Biquad {
            val a = 10.0.pow(gainDB / 40)
            val w = 2 * PI * f0 / fs
            val c = cos(w)
            val alpha = sin(w) / 2 * kotlin.math.sqrt(2.0)
            val sa = 2 * kotlin.math.sqrt(a) * alpha
            val a0 = (a + 1) + (a - 1) * c + sa
            return Biquad(
                a * ((a + 1) - (a - 1) * c + sa) / a0, 2 * a * ((a - 1) - (a + 1) * c) / a0, a * ((a + 1) - (a - 1) * c - sa) / a0,
                -2 * ((a - 1) + (a + 1) * c) / a0, ((a + 1) + (a - 1) * c - sa) / a0,
            )
        }
    }
}
