package org.wonderly.omnivox.qrz

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.wonderly.omnivox.Secrets
import org.wonderly.omnivox.Store
import org.wonderly.omnivox.httpRequest

/** A station as QRZ.com's XML service describes it. */
data class QrzStation(
    val call: String,
    val name: String,
    val qth: String,
    val grid: String,
    val country: String,
    /** The primary photo's URL, if the station has one. */
    val image: String?,
)

/**
 * QRZ.com, the way MSeven used it:
 *  - Transmit is allowed once the operator has proven a QRZ account for
 *    their callsign, either with a working QRZ login (XML service) or with
 *    their QRZ Logbook API key.
 *  - The login also looks up heard stations and their QRZ page photos;
 *    each callsign is looked up at most once per run (see [lookup]).
 *  - The API key writes contacts to the operator's QRZ logbook.
 *
 * The QRZ password and the API key are kept only in the system password
 * store (Secrets) and only sent to xmldata.qrz.com / logbook.qrz.com, in
 * POST bodies, never in URLs or logs. Main thread only.
 */
object Qrz {
    const val AGENT = "Omnivox-1.0"
    private const val XML = "https://xmldata.qrz.com/xml/current/"
    private const val LOGBOOK = "https://logbook.qrz.com/api"
    private const val PASSWORD = "QRZ:password"
    private const val API_KEY = "QRZ:apikey"

    /** QRZ refuses floods of session requests; after a failed login wait this long. */
    private const val LOGIN_BACKOFF_SECONDS = 300

    private val scope: CoroutineScope = MainScope()

    /** The saved QRZ username (normally the operator's callsign). */
    var username by mutableStateOf(Store.get("qrz.username") ?: "")
        private set
    /** The callsign the QRZ login proved; null if not signed in. */
    var loginCall by mutableStateOf<String?>(null)
        private set
    /** The callsign whose logbook the API key opens; null if none or not checked. */
    var logbookCall by mutableStateOf<String?>(null)
        private set
    /** True while QRZ hasn't answered the sign-in yet. */
    var checking by mutableStateOf(false)
        private set
    /** What QRZ last said about signing in, for Settings. */
    var message by mutableStateOf("")
        private set
    /** Whether the login has a QRZ XML subscription (full lookups and page photos). */
    var subscriber by mutableStateOf(false)
        private set

    /** Why the QRZ login last failed (wrong password, unreachable), or null. */
    var loginError by mutableStateOf<String?>(null)
        private set
    /** Why the Logbook API key last failed, or null. */
    var keyError by mutableStateOf<String?>(null)
        private set
    /** Whether a QRZ password / Logbook API key is in the password store. */
    var passwordSaved by mutableStateOf(Secrets.get(PASSWORD) != null)
        private set
    var apiKeySaved by mutableStateOf(Secrets.get(API_KEY) != null)
        private set

    private var sessionKey: String? = null
    private var loginBlockedUntil: TimeSource.Monotonic.ValueTimeMark? = null
    private var started = false

    fun hasSavedPassword() = passwordSaved
    fun hasSavedApiKey() = apiKeySaved

    private fun savePassword(pw: String?) { Secrets.put(PASSWORD, pw); passwordSaved = Secrets.get(PASSWORD) != null }
    private fun saveApiKey(key: String?) { Secrets.put(API_KEY, key); apiKeySaved = Secrets.get(API_KEY) != null }

    /** For re-checking from Settings without retyping; never shown. */
    internal fun savedPassword() = Secrets.get(PASSWORD)
    internal fun savedApiKey() = Secrets.get(API_KEY)

    // ---- transmit authorization ------------------------------------------------

    /** The base callsign: "W5GGW/P" and "VE3/W5GGW" are both W5GGW. */
    fun baseCall(call: String): String {
        val parts = call.trim().uppercase().split('/').filter { it.isNotEmpty() }
        return parts.filter { p -> p.any(Char::isDigit) && p.any(Char::isLetter) }.maxByOrNull { it.length }
            ?: parts.maxByOrNull { it.length } ?: ""
    }

    /** True if QRZ has proven an account for [callsign], so it may transmit. */
    fun authorizes(callsign: String): Boolean {
        val b = baseCall(callsign)
        if (b.isEmpty()) return false
        return listOfNotNull(loginCall, logbookCall).any { baseCall(it) == b }
    }

    /** Why [callsign] may not transmit yet, or null if it may. */
    fun txNeeds(callsign: String): String? {
        if (authorizes(callsign)) return null
        if (checking) return "Checking your QRZ.com sign-in…"
        val proven = listOfNotNull(loginCall, logbookCall).firstOrNull()
        if (proven != null) return "Your QRZ.com account is $proven, but your callsign is ${callsign.ifBlank { "not set" }}."
        return "To transmit, sign in to QRZ.com in Settings (your QRZ login or Logbook API key)."
    }

    // ---- signing in ------------------------------------------------------------

    /**
     * Signs in with the saved credentials, once, at start. If QRZ can't be
     * reached yet (no network at launch, waking from sleep) it tries again
     * after 5, 15, 30 and 60 seconds, then every 2 minutes, so a saved
     * login isn't mistaken for a missing one.
     */
    fun start() {
        if (started) return
        started = true
        val pw = Secrets.get(PASSWORD)
        val key = Secrets.get(API_KEY)
        if ((username.isEmpty() || pw == null) && key == null) return
        scope.launch {
            val waits = listOf(5, 15, 30, 60)
            var attempt = 0
            while (true) {
                var unreachable = false
                val finished = kotlinx.coroutines.CompletableDeferred<Unit>()
                signIn(username, pw ?: "", key ?: "", save = false) { finished.complete(Unit) }
                finished.await()
                if (message.contains("could not be reached") || message.contains("server error")) unreachable = true
                if (!unreachable || loginCall != null || logbookCall != null) return@launch
                kotlinx.coroutines.delay((waits.getOrNull(attempt++) ?: 120).seconds)
                if (loginCall != null || logbookCall != null) return@launch // signed in from Settings meanwhile
            }
        }
    }

    /**
     * Checks a login and/or API key with QRZ; whatever works is saved (the
     * secrets in the password store). Blank fields clear what was saved.
     */
    fun signIn(user: String, password: String, apiKey: String, save: Boolean = true, done: (Boolean) -> Unit) {
        val u = user.trim()
        val key = apiKey.trim()
        checking = true
        message = ""
        scope.launch {
            val notes = ArrayList<String>()
            var ok = false
            if (save) {
                username = u
                Store.put("qrz.username", u.ifEmpty { null })
            }
            if (u.isNotEmpty() && password.isNotEmpty()) {
                val r = withContext(Dispatchers.IO) { xmlLogin(u, password) }
                if (r.error == null) {
                    ok = true
                    loginError = null
                    if (save) savePassword(password)
                    notes.add("Signed in as ${loginCall}" + if (subscriber) " (XML subscriber)." else " (no XML subscription: lookups are limited).")
                } else {
                    loginCall = null
                    loginError = r.error
                    notes.add("QRZ login: ${r.error}")
                }
            } else {
                loginCall = null
                loginError = null
                sessionKey = null
                if (save) savePassword(null)
            }
            if (key.isNotEmpty()) {
                val (call, error) = withContext(Dispatchers.IO) { logbookStatus(key) }
                if (call != null) {
                    ok = true
                    logbookCall = call
                    keyError = null
                    if (save) saveApiKey(key)
                    notes.add("Logbook API key works for $call.")
                } else {
                    logbookCall = null
                    keyError = error
                    notes.add("Logbook API key: $error")
                }
            } else {
                logbookCall = null
                keyError = null
                if (save) saveApiKey(null)
            }
            checking = false
            message = notes.joinToString(" ")
            if (message.isNotEmpty()) println("QRZ: $message")
            done(ok)
        }
    }

    fun signOut() {
        loginCall = null
        logbookCall = null
        sessionKey = null
        subscriber = false
        loginError = null
        keyError = null
        message = "Signed out."
        savePassword(null)
        saveApiKey(null)
    }

    private class LoginResult(val error: String?)

    /** IO thread. Sets the session key and loginCall from the answer. */
    private fun xmlLogin(user: String, password: String): LoginResult {
        val r = httpRequest(XML, form(mapOf("username" to user, "password" to password, "agent" to AGENT)))
            ?: return LoginResult("QRZ.com could not be reached")
        if (r.status != 200) return LoginResult("server error ${r.status}")
        val xml = r.text
        val key = tag(xml, "Key")
        if (key == null) {
            return LoginResult(tag(xml, "Error") ?: "unexpected answer from QRZ")
        }
        sessionKey = key
        loginCall = user.uppercase()
        subscriber = tag(xml, "SubExp")?.let { !it.contains("non-subscriber", true) } ?: false
        loginBlockedUntil = null
        return LoginResult(null)
    }

    /** IO thread. The logbook owner's callsign, or null and why not. */
    private fun logbookStatus(key: String): Pair<String?, String> {
        val r = httpRequest(LOGBOOK, form(mapOf("KEY" to key, "ACTION" to "STATUS")))
            ?: return null to "QRZ.com could not be reached"
        if (r.status != 200) return null to "server error ${r.status}"
        val f = answer(r.text)
        if (f["RESULT"] == "OK") {
            val call = f["CALLSIGN"]?.uppercase()
            return if (call.isNullOrEmpty()) null to "QRZ did not say whose logbook this is" else call to ""
        }
        return null to (f["REASON"] ?: "refused")
    }

    /** IO thread: a working session key, logging in again if it has lapsed. */
    private fun session(): String? {
        sessionKey?.let { return it }
        val user = username
        if (user.isEmpty()) return null
        loginBlockedUntil?.let { if (it.hasNotPassedNow()) return null }
        val pw = Secrets.get(PASSWORD) ?: return null
        val r = xmlLogin(user, pw)
        if (r.error != null) {
            loginBlockedUntil = TimeSource.Monotonic.markNow() + LOGIN_BACKOFF_SECONDS.seconds
            println("QRZ login failed (${r.error}); not retrying for ${LOGIN_BACKOFF_SECONDS}s")
        }
        return sessionKey
    }

    // ---- lookups (once per callsign per run) --------------------------------------

    private val looked = HashMap<String, QrzStation?>()
    private val lookWaiting = HashMap<String, MutableList<(QrzStation?) -> Unit>>()

    /** The answer for [call] if it has been looked up this run. */
    fun cached(call: String): QrzStation? = looked[baseCall(call)]

    /**
     * Looks [call] up once per run; done gets the station, or null if QRZ
     * has no record (remembered) or could not answer (not remembered, so a
     * later talk spurt tries again).
     */
    fun lookup(call: String, done: (QrzStation?) -> Unit) {
        val c = baseCall(call)
        if (c.isEmpty() || loginCall == null) return done(null)
        if (looked.containsKey(c)) return done(looked[c])
        val w = lookWaiting.getOrPut(c) { mutableListOf() }
        w.add(done)
        if (w.size > 1) return
        scope.launch {
            val (station, known) = withContext(Dispatchers.IO) { xmlLookup(c) }
            if (known) looked[c] = station
            lookWaiting.remove(c)?.forEach { it(station) }
        }
    }

    /** IO thread. (station, true) when QRZ answered, (null, false) when it could not. */
    private fun xmlLookup(call: String, retry: Boolean = true): Pair<QrzStation?, Boolean> {
        val key = session() ?: return null to false
        val r = httpRequest(XML, form(mapOf("s" to key, "callsign" to call))) ?: return null to false
        if (r.status != 200) return null to false
        val xml = r.text
        tag(xml, "Error")?.let { err ->
            if (err.contains("not found", true)) return null to true
            if (err.contains("session", true) || err.contains("timeout", true) || err.contains("invalid", true)) {
                sessionKey = null
                if (retry) return xmlLookup(call, false)
            }
            println("QRZ lookup $call: $err")
            return null to false
        }
        val block = xml.substringAfter("<Callsign>", "")
        val got = tag(block, "call") ?: return null to true
        val first = tag(block, "nickname")?.takeIf { it.isNotBlank() } ?: tag(block, "fname") ?: ""
        val name = listOf(first, tag(block, "name") ?: "").filter { it.isNotBlank() }.joinToString(" ")
        val qth = listOf("addr2", "state", "country").mapNotNull { tag(block, it) }.filter { it.isNotBlank() }.joinToString(", ")
        return QrzStation(
            call = got.uppercase(),
            name = name,
            qth = qth,
            grid = tag(block, "grid") ?: "",
            country = tag(block, "country") ?: "",
            image = tag(block, "image")?.takeIf { it.startsWith("http") },
        ) to true
    }

    // ---- QRZ page photos (once per callsign per run; files cached) ------------------

    private val photos = HashMap<String, List<String>>()
    private val photoWaiting = HashMap<String, MutableList<(List<String>) -> Unit>>()

    /**
     * The image URLs on [call]'s QRZ page: the primary photo, then every
     * <img> in the biography. The biography comes from the XML service's
     * html= request (QRZ subscribers); otherwise from the public page at
     * www.qrz.com/db/CALL, keeping only QRZ-hosted member photos. Once per
     * callsign per run; the images themselves are cached on disk by
     * [ImageCache].
     */
    fun pagePhotos(call: String, done: (List<String>) -> Unit) {
        val c = baseCall(call)
        if (c.isEmpty()) return done(emptyList())
        photos[c]?.let { return done(it) }
        val w = photoWaiting.getOrPut(c) { mutableListOf() }
        w.add(done)
        if (w.size > 1) return
        val primary = looked[c]?.image
        scope.launch {
            val found = withContext(Dispatchers.IO) { scrapePhotos(c) }
            val all = (listOfNotNull(primary) + found).distinct()
            photos[c] = all
            photoWaiting.remove(c)?.forEach { it(all) }
        }
    }

    /** IO thread. */
    private fun scrapePhotos(call: String): List<String> {
        val key = if (loginCall != null) session() else null
        if (key != null) {
            val r = httpRequest(XML, form(mapOf("s" to key, "html" to call)))
            if (r != null && r.status == 200 && !r.text.contains("<QRZDatabase", true)) {
                return imgSources(r.text, "https://www.qrz.com/")
            }
        }
        val page = httpRequest("https://www.qrz.com/db/$call") ?: return emptyList()
        if (page.status != 200) return emptyList()
        return imgSources(page.text, "https://www.qrz.com/").filter { u ->
            val host = u.substringAfter("://").substringBefore('/').lowercase()
            host.startsWith("cdn-bio.") || host.startsWith("cdn-xml.") || host.startsWith("s3.")
        }
    }

    private val IMG = Regex("""<img\b[^>]*?\bsrc\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE)

    internal fun imgSources(html: String, base: String): List<String> =
        IMG.findAll(html).mapNotNull { m ->
            val raw = (m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues[3] }).trim().replace("&amp;", "&")
            when {
                raw.isEmpty() || raw.startsWith("data:") -> null
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("http://") || raw.startsWith("https://") -> raw
                raw.startsWith("/") -> base.trimEnd('/') + raw
                else -> base + raw
            }
        }.filterNot { it.endsWith(".svg", true) || it.contains("spacer", true) || it.contains("pixel", true) }
            .distinct().toList()

    // ---- logbook -------------------------------------------------------------

    /** Adds an ADIF record to the operator's QRZ logbook; done gets null on success, else why not. */
    fun logContact(adif: String, done: (String?) -> Unit) {
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                val key = Secrets.get(API_KEY) ?: return@withContext "Add your QRZ Logbook API key in Settings."
                val r = httpRequest(LOGBOOK, form(mapOf("KEY" to key, "ACTION" to "INSERT", "ADIF" to adif)))
                    ?: return@withContext "QRZ.com could not be reached."
                if (r.status != 200) return@withContext "QRZ server error ${r.status}."
                val f = answer(r.text)
                when (f["RESULT"]) {
                    "OK", "REPLACE" -> null
                    else -> "QRZ: " + (f["REASON"] ?: "refused the record")
                }
            }
            println(if (error == null) "QRZ logbook: contact logged" else "QRZ logbook: $error")
            done(error)
        }
    }

    // ---- helpers ---------------------------------------------------------------

    internal fun tag(xml: String, name: String): String? {
        val open = "<$name>"
        val i = xml.indexOf(open)
        if (i < 0) return null
        val j = xml.indexOf("</$name>", i + open.length)
        if (j < 0) return null
        return xml.substring(i + open.length, j).trim()
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
    }

    /** The logbook API's "RESULT=OK&COUNT=3&..." answer. */
    internal fun answer(text: String): Map<String, String> =
        text.trim().split('&').mapNotNull { p ->
            val k = p.substringBefore('=', "")
            if (k.isEmpty()) null else k.uppercase() to urlDecode(p.substringAfter('='))
        }.toMap()

    internal fun form(fields: Map<String, String>): String =
        fields.entries.joinToString("&") { (k, v) -> urlEncode(k) + "=" + urlEncode(v) }

    internal fun urlEncode(s: String): String {
        val sb = StringBuilder()
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') sb.append(ch)
            else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
        return sb.toString()
    }

    internal fun urlDecode(s: String): String {
        val out = ArrayList<Byte>()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '%' && i + 2 < s.length) {
                val v = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (v != null) { out.add(v.toByte()); i += 3; continue }
            }
            if (ch == '+') out.add(' '.code.toByte()) else out.addAll(ch.toString().encodeToByteArray().toList())
            i++
        }
        return out.toByteArray().decodeToString()
    }
}
