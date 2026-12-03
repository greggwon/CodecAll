package org.wonderly.omnivox.net

import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps each registered account logged in to its directory while at least
 * one EchoLink channel uses it, so other stations accept connections from
 * it: a login at once, then every 360 s (BUSY while a station connection
 * is up), and a logoff when the last channel goes. Main thread only; the
 * directory exchanges run on Dispatchers.IO.
 */
object EchoLinkPresence {
    const val REFRESH_SECONDS = 360

    /** The outcome of a login: the server address, or the error. */
    class Result(val server: String?, val error: String?)

    /** By callsign: when the last good login was, and the last error. */
    val lastLogin = HashMap<String, TimeSource.Monotonic.ValueTimeMark>()
    val lastError = HashMap<String, String>()
    private val channels = HashMap<Any, EchoLinkDirectory.Account>()
    private val busy = HashSet<String>()
    private val main = MainScope()
    private val io = CoroutineScope(Dispatchers.IO)
    private var timer: Job? = null

    private fun accounts(): Map<String, EchoLinkDirectory.Account> =
        channels.values.filter { it.callsign.isNotEmpty() && it.password.isNotEmpty() }.associateBy { it.key() }

    /** Adds or updates a channel's account; logs it in if it is new or changed. */
    fun register(id: Any, account: EchoLinkDirectory.Account) {
        val before = accounts()
        channels[id] = account
        val key = account.key()
        val now = accounts()[key]
        if (now != null && now != before[key]) login(key)
        if (timer == null) {
            timer = main.launch {
                while (isActive) {
                    delay(REFRESH_SECONDS * 1000L)
                    accounts().keys.forEach { login(it) }
                }
            }
        }
    }

    fun unregister(id: Any) {
        val old = channels.remove(id) ?: return
        if (!accounts().containsKey(old.key()) && old.password.isNotEmpty()) {
            io.launch { EchoLinkDirectory.logoff(old) }
            lastLogin.remove(old.key())
            lastError.remove(old.key())
        }
        if (channels.isEmpty()) {
            timer?.cancel()
            timer = null
        }
    }

    /** A station connection for this callsign started or ended. */
    fun setBusy(callsign: String, on: Boolean) {
        val key = callsign.uppercase()
        if (on) busy.add(key) else busy.remove(key)
        if (!on && accounts().containsKey(key)) login(key)
    }

    /** Logs in now (also before every station contact); done gets the result on the main thread. */
    fun login(account: EchoLinkDirectory.Account, busy: Boolean, done: (Result) -> Unit) {
        val key = account.key()
        main.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    Result(EchoLinkDirectory.login(account, busy), null)
                } catch (e: Exception) {
                    Result(null, e.message ?: e.toString())
                }
            }
            if (r.error == null) {
                lastLogin[key] = TimeSource.Monotonic.markNow()
                lastError.remove(key)
            } else {
                lastError[key] = r.error
            }
            done(r)
        }
    }

    private fun login(key: String) {
        val a = accounts()[key] ?: return
        login(a, busy.contains(key)) { r -> if (r.error != null) println("EchoLink $key: ${r.error}") }
    }
}
