package org.wonderly.omnivox

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** App-wide settings, kept in Store; Compose state, so screens follow them. */
object Settings {
    var outGainDB by double("outputGainDB", 18.0)
    var outHighPass by flag("outputHighPass", true)
    var outLowMidCut by flag("outputLowMidCut", false)
    var outLowPass by flag("outputLowPass", false)
    var outCompressor by flag("outputCompressor", true)
    var muted by flag("muted", false)
    var txHighPass by flag("txHighPass", true)
    var txLowMidCut by flag("txLowMidCut", true)
    var txCompressor by flag("txCompressor", false)
    var txAgc by flag("txAgc", true)
    /** Transmit tone tilt, -1 (darker) ... 0 (flat) ... +1 (brighter); see [Tone]. */
    var txTone by double("txTone", 0.0)
    /** The microphone AGC's gain at the end of the last transmission, dB. */
    var txAgcGainDB by double("txAgcGainDB", 0.0)

    private fun flag(key: String, def: Boolean) = Saved(key, Store.get(key)?.toBooleanStrictOrNull() ?: def) { it.toString() }

    private fun double(key: String, def: Double) = Saved(key, Store.get(key)?.toDoubleOrNull() ?: def) { it.toString() }

    class Saved<T>(private val key: String, initial: T, private val format: (T) -> String) {
        private val state = mutableStateOf(initial)

        operator fun getValue(owner: Any?, property: kotlin.reflect.KProperty<*>): T = state.value

        operator fun setValue(owner: Any?, property: kotlin.reflect.KProperty<*>, value: T) {
            state.value = value
            Store.put(key, format(value))
        }
    }
}
