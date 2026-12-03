package org.wonderly.omnivox.lookup

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.wonderly.omnivox.httpGet

/**
 * Callsign lookup for the numeric radio IDs DMR and P25 (which uses DMR
 * IDs) carry, from radioid.net's public user API
 * (https://radioid.net/api/dmr/user/?id=N). Answers are kept in memory for
 * the run. Main thread only.
 */
object RadioIDs {
    /** radioid.net's registration for an ID. */
    data class User(val callsign: String, val name: String, val place: String)

    private val cache = HashMap<Int, User?>()
    private val waiting = HashMap<Int, MutableList<(User?) -> Unit>>()
    private val scope: CoroutineScope = MainScope()

    /** The cached answer, or null if not known (yet). */
    fun cached(id: Int): User? = cache[id]

    /** Calls done on the main thread with the registration, or null if there is none. */
    fun lookup(id: Int, done: (User?) -> Unit) {
        if (cache.containsKey(id)) {
            done(cache[id])
            return
        }
        val w = waiting.getOrPut(id) { mutableListOf() }
        w.add(done)
        if (w.size > 1) return
        scope.launch {
            val body = withContext(Dispatchers.IO) { httpGet("https://radioid.net/api/dmr/user/?id=$id") }
            val u = body?.let { parse(it) }
            if (body != null) cache[id] = u
            waiting.remove(id)?.forEach { it(u) }
        }
    }

    /** {"count":1,"results":[{"callsign":"W5GGW","fname":"Gregg","surname":"","city":...,"state":...,"country":...}]} */
    private fun parse(json: String): User? {
        val call = field(json, "callsign")
        if (call.isEmpty()) return null
        val name = (field(json, "fname") + " " + field(json, "surname")).trim()
        val place = listOf("city", "state", "country").map { field(json, it) }.filter { it.isNotEmpty() }.joinToString(", ")
        return User(call.uppercase(), name, place)
    }

    private fun field(json: String, key: String): String =
        Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)?.replace("\\/", "/") ?: ""
}
