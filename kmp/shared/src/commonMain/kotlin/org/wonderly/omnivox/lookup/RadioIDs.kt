package org.wonderly.omnivox.lookup

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import org.wonderly.omnivox.CacheFiles
import org.wonderly.omnivox.Store
import org.wonderly.omnivox.httpRequest

/**
 * Callsign lookup for the numeric radio IDs DMR and P25 (which uses DMR
 * IDs) carry, and NXDN's own 16-bit IDs, from radioid.net's public user
 * APIs (https://radioid.net/api/dmr/user/?id=N, .../api/nxdn/user/?id=N,
 * the same reply): [DMR] and [NXDN]. Main thread only.
 *
 * radioid.net rate-limits its API, and a busy talkgroup brings a new ID
 * every few seconds, so lookups are frugal:
 *  - the [MAX_ENTRIES] most recently heard IDs are kept, on disk too
 *    (radioid.tsv, radioid-nxdn.tsv in the cache folder), so regulars are never asked about
 *    again: registrations don't change for years. An ID that isn't
 *    registered is asked about again after a day;
 *  - one request at a time, at least [SPACING_MS] apart, newest ID first
 *    (the station talking now matters most);
 *  - a refusal (429, any other error, or no answer) stops all lookups
 *    for at least 5 minutes, doubling to 30 while refusals continue;
 *    queued IDs wait. The pause is saved, so a restart doesn't skip it.
 */
@OptIn(ExperimentalTime::class)
class RadioIDs private constructor(private val plan: String, private val file: String, private val pauseKey: String) {
    /** radioid.net's registration for an ID. */
    data class User(val callsign: String, val name: String, val place: String)

    companion object {
        val DMR = RadioIDs("dmr", "radioid.tsv", "radioidPausedUntil")
        val NXDN = RadioIDs("nxdn", "radioid-nxdn.tsv", "radioidNxdnPausedUntil")

        private const val MISSING_TTL = 24L * 3600
        private const val SPACING_MS = 1500L
        private const val MIN_BACKOFF_MS = 5 * 60_000L
        private const val MAX_BACKOFF_MS = 30 * 60_000L
        private const val MAX_QUEUE = 40
        private const val MAX_ENTRIES = 100
    }

    private class Entry(val user: User?, val at: Long)

    /** Least recently used first: [touch] moves an ID to the end. */
    private val cache = LinkedHashMap<Int, Entry>()
    private val waiting = HashMap<Int, MutableList<(User?) -> Unit>>()
    /** IDs to ask about, newest first. */
    private val queue = ArrayDeque<Int>()
    private val scope: CoroutineScope = MainScope()
    private var worker: Job? = null
    private var loaded = false
    private var saving = false
    private var backoffMs = 0L

    private fun now() = Clock.System.now().epochSeconds

    /** The cached answer, or null if not known (yet). */
    fun cached(id: Int): User? = cache[id]?.user

    /** Calls done on the main thread with the registration, or null if there is none. */
    fun lookup(id: Int, done: (User?) -> Unit) {
        if (!loaded) {
            // The disk cache first, once; lookups queue meanwhile.
            loaded = true
            scope.launch {
                val text = withContext(Dispatchers.IO) { CacheFiles.read(file)?.decodeToString() }
                // The file is least recently used first, like the map.
                text?.lineSequence()?.forEach { line -> parseLine(line)?.let { (k, e) -> if (k !in cache) cache[k] = e } }
                // Answer what arrived while loading, from the cache where possible.
                for (k in waiting.keys.toList()) {
                    val e = cache[k] ?: continue
                    waiting.remove(k)?.forEach { it(e.user) }
                    queue.remove(k)
                    if (stale(e)) enqueue(k)
                }
                startWorker()
            }
        }
        val e = cache[id]
        if (e != null) {
            touch(id, e)
            done(e.user)
            if (stale(e)) enqueue(id)
            return
        }
        waiting.getOrPut(id) { mutableListOf() }.add(done)
        enqueue(id)
    }

    private fun stale(e: Entry) = e.user == null && now() - e.at > MISSING_TTL

    /** Heard again: now the most recently used. */
    private fun touch(id: Int, e: Entry) {
        cache.remove(id)
        cache[id] = e
        save()
    }

    private fun put(id: Int, e: Entry) {
        cache.remove(id)
        cache[id] = e
        while (cache.size > MAX_ENTRIES) cache.remove(cache.keys.first())
        save()
    }

    private fun enqueue(id: Int) {
        queue.remove(id)
        queue.addFirst(id)
        // An overflowing queue drops its oldest IDs; their stations have
        // long stopped talking (and their callbacks get nothing).
        while (queue.size > MAX_QUEUE) waiting.remove(queue.removeLast())
        if (loaded) startWorker()
    }

    private fun startWorker() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            // A pause from an earlier run still holds.
            val until = Store.get(pauseKey)?.toLongOrNull() ?: 0L
            val left = until - now()
            if (left > 0) delay(left * 1000)
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                val reply = withContext(Dispatchers.IO) { httpRequest("https://radioid.net/api/$plan/user/?id=$id") }
                if (reply == null || reply.status != 200) {
                    // Refused or unreachable: put it back and pause everything.
                    queue.addFirst(id)
                    backoffMs = (backoffMs * 2).coerceIn(MIN_BACKOFF_MS, MAX_BACKOFF_MS)
                    Store.put(pauseKey, (now() + backoffMs / 1000).toString())
                    println("radioid.net $plan: ${reply?.status ?: "no answer"}; no lookups for ${backoffMs / 60_000} min")
                    delay(backoffMs)
                    continue
                }
                backoffMs = 0
                val u = parse(reply.text)
                put(id, Entry(u, now()))
                waiting.remove(id)?.forEach { it(u) }
                delay(SPACING_MS)
            }
        }
    }

    /** Writes the cache to disk, at most every few seconds. */
    private fun save() {
        if (saving) return
        saving = true
        scope.launch {
            delay(5000)
            saving = false
            val text = buildString {
                for ((k, e) in cache) {
                    val u = e.user
                    append(k).append('\t').append(e.at).append('\t')
                    if (u != null) append(clean(u.callsign)).append('\t').append(clean(u.name)).append('\t').append(clean(u.place))
                    append('\n')
                }
            }
            withContext(Dispatchers.IO) { CacheFiles.write(file, text.encodeToByteArray()) }
        }
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

    private fun parseLine(line: String): Pair<Int, Entry>? {
        val f = line.split('\t')
        if (f.size < 2) return null
        val id = f[0].toIntOrNull() ?: return null
        val at = f[1].toLongOrNull() ?: return null
        val user = if (f.size >= 5 && f[2].isNotEmpty()) User(f[2], f[3], f[4]) else null
        return id to Entry(user, at)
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
