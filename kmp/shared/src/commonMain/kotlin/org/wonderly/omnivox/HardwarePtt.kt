package org.wonderly.omnivox

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * A radio's own PTT button (network radios such as the UNIWA F400 and
 * Inrico models). Each maker wires it differently: some send a key, some a
 * broadcast. The platform (Android's MainActivity) reports what it sees;
 * this decides whether it's the PTT button and starts or stops transmitting
 * on the live session.
 *
 * Broadcasts with a PTT action are always taken. Keys are taken only for the
 * key code saved in Settings ("Learn"), F11 by default, which UNIWA uses.
 */
object HardwarePtt {
    /** True where the platform reports buttons (Android). */
    var supported = false

    /** The app's model, for the live session; App sets it. */
    var state: AppState? = null

    /** While true, the next key is saved as the PTT key instead of acted on. */
    var learning by mutableStateOf(false)

    /** What the last button press was, for Settings to show. */
    var lastSeen by mutableStateOf<String?>(null)

    /**
     * Whether this device has a PTT button: a press has been seen (kept
     * from then on), or it's a radio known to have one ([knownRadio]). The
     * channel screen then leaves out its big on-screen button, unless
     * Settings.screenPtt asks for it.
     */
    val present get() = seen || knownRadio
    private var seen by mutableStateOf(Store.get(SEEN) == "true")
    /** A radio known to have a PTT button (UNIWA), set by the platform. */
    var knownRadio by mutableStateOf(false)

    var keyCode by mutableStateOf(Store.get(KEY)?.toIntOrNull() ?: DEFAULT_KEY)
        private set

    private var down = false
    /** Whether the press came from a key, which only the screen receives. */
    private var byKey = false

    /**
     * A key went down or up; [name] is the platform's name for it.
     * Returns true if it's the PTT key (or was just learned), so the
     * platform keeps it from other controls.
     */
    fun key(code: Int, name: String, pressed: Boolean): Boolean {
        if (learning) {
            if (!pressed) return true
            keyCode = code
            Store.put(KEY, code.toString())
            learning = false
            lastSeen = "Learned $name ($code)"
            return true
        }
        if (code != keyCode) return false
        press(pressed, name, key = true)
        return true
    }

    /**
     * A broadcast with a PTT action ([action] says which way). Radios send
     * several for one press (a generic one, Zello's, ...), and the screen and
     * the listening service may each receive them: repeats of the same
     * press change nothing.
     */
    fun broadcast(action: String, pressed: Boolean) {
        if (learning) {
            learning = false
            lastSeen = "This radio sends $action: it works without learning"
            // The rest of this press's broadcasts aren't a press of their own.
            ignoreUntilUp = pressed
            return
        }
        if (ignoreUntilUp) {
            if (!pressed) ignoreUntilUp = false
            return
        }
        press(pressed, action)
    }

    /** The press that ended learning is still held: ignore it until released. */
    private var ignoreUntilUp = false

    /** The screen went away: a held key's release will never arrive. */
    fun releaseKey() {
        if (down && byKey) press(false, "screen closed")
    }

    /** Listening stopped: nothing more will arrive. */
    fun release() {
        if (down) press(false, "stopped")
    }

    private fun press(pressed: Boolean, what: String, key: Boolean = false) {
        if (pressed == down) return
        down = pressed
        byKey = key
        lastSeen = "PTT ${if (pressed) "pressed" else "released"}: $what"
        if (pressed && !seen) {
            seen = true
            Store.put(SEEN, "true")
        }
        val s = state?.session ?: return
        if (pressed) s.startTransmit() else s.stopTransmit()
    }

    fun resetKey() {
        keyCode = DEFAULT_KEY
        Store.put(KEY, DEFAULT_KEY.toString())
        lastSeen = null
    }

    private const val KEY = "pttKeyCode"
    private const val SEEN = "pttButtonSeen"

    /** Android's KEYCODE_F11, which UNIWA radios send for PTT. */
    const val DEFAULT_KEY = 141
}

/**
 * Android's Back gesture: what it does in the app right now (App sets it),
 * or null to leave the app as usual.
 */
object SystemBack {
    var action: (() -> Unit)? = null
}
