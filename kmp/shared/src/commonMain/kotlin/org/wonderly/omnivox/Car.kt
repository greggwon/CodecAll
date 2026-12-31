package org.wonderly.omnivox

import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The app's model for the whole process: the phone's screen, CarPlay and Android Auto share it. Main thread. */
object AppModel {
    private var state: AppState? = null

    fun get(): AppState = state ?: AppState().also { state = it }

    /** The model if anything has made it yet. */
    fun peek(): AppState? = state
}

/**
 * What a car's screen and buttons (CarPlay, Android Auto) and the lock
 * screen's media controls do. Main thread.
 *
 * The play/pause button (the steering wheel's, the dashboard's, a
 * headset's) does what [buttonMode] says, MSeven's three modes:
 *  - PTT (the default): connected, it starts and stops transmitting, one
 *    press each; not connected, nothing.
 *  - Connect/Disconnect: connects the channel last picked or connected,
 *    or disconnects.
 *  - Mute/Unmute: mutes or unmutes received audio.
 * In every mode a press while transmitting stops the transmission.
 * A car or headset coming or going sends pause or play on its own; one
 * that arrives within ROUTE_SETTLE_MS of the audio device changing is not
 * taken as a press while not transmitting, so it can never key the
 * microphone (MSeven found it keying an open mic in a pocket). While
 * transmitting every press acts: it can only stop.
 * Next and previous move along the channel list, connecting the new
 * channel if one was connected.
 */
object Car {
    /** A channel as the car lists it. */
    class Item(val key: Long, val title: String, val subtitle: String, val playing: Boolean, val protocol: String = "")

    /**
     * Now Playing. title: the channel; artist: who's talking (callsign,
     * name, place) or the connection's status; transmitting: we are.
     * call, name, qth and photo are the talker's, for the car's full
     * screen: the callsign large, name and QTH under it, the QRZ photo.
     */
    class NowPlaying(
        val key: Long,
        val title: String,
        val artist: String,
        val connected: Boolean,
        val transmitting: Boolean,
        /**
         * Shown as playing: connected, transmitting too, so the car keeps
         * this app on its screen; the title says when we transmit.
         */
        val playing: Boolean,
        val call: String? = null,
        val name: String? = null,
        val qth: String? = null,
        /** The talker's QRZ photo URL; [photoBytes] once it has loaded. */
        val photo: String? = null,
        /** The shown station is talking now (not just the last heard). */
        val onAir: Boolean = false,
        /** Still connecting: the car shows it as loading. */
        val connecting: Boolean = false,
        /** Why it isn't connected (failed, or refused), for the car to show; null when fine. */
        val problem: String? = null,
        /** Received audio muted: the second line says so (MSeven's "Connected (Muted)"). */
        val muted: Boolean = false,
    ) {
        /**
         * The car's lines, as MSeven sets them (its users like it in the car):
         * title "CALL - Name"; the second line the QTH, else the channel, as
         * Bluetooth displays often show only these two; the third, extra,
         * the channel. On air shows in the picture, not in words: the photo
         * framed green while the station talks, the icon on red while we
         * transmit. Nobody heard yet: the channel and its status.
         */
        val line1: String
            get() = when {
                transmitting -> "Transmitting…"
                call != null -> listOfNotNull(call, name).joinToString(" - ")
                else -> title
            }
        val line2: String
            get() = when {
                transmitting -> "" // the red picture says it; no words to read while driving
                muted -> "Muted · " + (if (call != null) qth ?: title else artist)
                call != null -> qth ?: title
                else -> artist
            }
        val line3: String get() = if (call != null || transmitting) title else ""

        /** The photo's file bytes, or null until it is downloaded. */
        fun photoBytes(): ByteArray? = photo?.let { org.wonderly.omnivox.qrz.ImageCache.bytes(it) }
    }

    /** Cancels a watch. */
    fun interface Watch {
        fun cancel()
    }

    const val ROUTE_SETTLE_MS = 2000L

    private val clock = TimeSource.Monotonic
    private var routeChangedAt: TimeSource.Monotonic.ValueTimeMark? = null

    /** When a car or headset button last started a transmission. */
    private var keyedAt: TimeSource.Monotonic.ValueTimeMark? = null

    /**
     * The platform saw the audio device change (a car or headset came or
     * went). A car can send its pause just before the phone reports its
     * Bluetooth going away, too early for the settle time to refuse it:
     * a transmission a button started within ROUTE_SETTLE_MS before this is
     * taken back, so walking away from the car never leaves the mic keyed.
     */
    fun audioRouteChanged() {
        routeChangedAt = clock.markNow()
        val since = keyedAt?.elapsedNow()?.inWholeMilliseconds ?: return
        val session = state.session?.takeIf { it.isActive && it.transmitting } ?: return
        if (since < ROUTE_SETTLE_MS) {
            println("${clockTime()} car: stop transmitting: the audio device changed ${since} ms after a button keyed the mic")
            session.stopTransmit()
            keyedAt = null
        }
    }

    private val state get() = AppModel.get()

    fun items(): List<Item> {
        val s = state
        return s.channels.map { c ->
            Item(c.key, c.title.ifBlank { c.name }, subtitle(c), s.sessionFor(c)?.isActive == true, c.protocol.label)
        }
    }

    private fun subtitle(c: Channel) = buildString {
        append(c.protocol.label)
        if (c.title.isNotBlank() && c.title != c.name) append(" · ").append(c.name)
    }

    /** Connects the channel (a pick from the car's list); why not, if it can't. */
    fun play(key: Long): String? {
        val s = state
        val c = s.channels.firstOrNull { it.key == key } ?: return refused("That channel is gone.")
        s.selected = c
        refusal = null
        if (s.sessionFor(c)?.isActive == true) return null
        s.cannotConnect(c)?.let { return refused(it) }
        s.connect(c)
        return null
    }

    /** Why the last pick could not connect, for the car's screen; cleared by the next pick. */
    private var refusal: String? = null

    private fun refused(why: String): String {
        // Shown on the car's screen: say where to fix it (Android Auto's rules).
        refusal = "$why Fix this in Omnivox on your phone when it's safe."
        return why
    }

    /**
     * The channels a spoken request names ("Hey Google, play US Wide 93
     * on Omnivox"): every word of it in the channel's title, name or
     * protocol, best first; with no words, the last channel.
     */
    fun search(query: String): List<Item> {
        val words = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() && it !in FILLER }
        if (words.isEmpty()) return listOfNotNull(resume())
        val all = items()
        fun text(i: Item) = (i.title + " " + i.subtitle).lowercase()
        val every = all.filter { i -> words.all { w -> w in text(i) } }
        if (every.isNotEmpty()) return every
        return all.map { i -> i to words.count { it in text(i) } }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    }

    private val FILLER = setOf("play", "on", "omnivox", "the", "channel", "reflector", "talkgroup", "tune", "to", "listen")

    /** The channel to offer when the car asks what played last: the connected or selected one. */
    fun resume(): Item? {
        val s = state
        val key = (s.session?.takeIf { it.isActive }?.channel ?: s.selected ?: s.channels.firstOrNull())?.key
        return items().firstOrNull { it.key == key }
    }

    fun nowPlaying(): NowPlaying? {
        val s = state
        val session = s.session?.takeIf { it.isActive }
        val c = session?.channel ?: s.selected ?: return null
        val t = session?.talker
        val failed = s.session?.takeIf { it.status == Session.Status.FAILED }?.statusText ?: refusal
        val artist = when {
            session == null -> failed ?: "Not connected"
            session.transmitting -> "Transmitting as ${s.station.callsign}"
            t != null -> talkerLine(t)
            else -> session.statusText
        }
        val tx = session?.transmitting == true
        // The station stays shown after it unkeys, until the next one (as
        // MSeven does): the operator reads it back while composing a reply.
        val talker = (t ?: session?.lastHeard?.firstOrNull())?.takeIf { !tx }
        val photo = talker?.qrz?.image?.also { org.wonderly.omnivox.qrz.ImageCache.load(it) }
        return NowPlaying(
            c.key, c.title.ifBlank { c.name }, artist, session != null, tx, session != null,
            call = talker?.let { it.user?.callsign ?: it.qrz?.call ?: it.callsign ?: it.who },
            name = talker?.let { it.qrz?.name?.takeIf { n -> n.isNotBlank() } ?: it.user?.name },
            qth = talker?.qrz?.qth?.takeIf { it.isNotBlank() },
            photo = photo,
            onAir = t != null,
            connecting = session?.status == Session.Status.CONNECTING,
            problem = if (session == null) failed else null,
            muted = Settings.muted,
        )
    }

    private fun talkerLine(t: Talker): String {
        val call = t.callsign ?: t.who
        val name = t.qrz?.name?.takeIf { it.isNotBlank() } ?: t.user?.name
        val place = t.qrz?.qth?.takeIf { it.isNotBlank() }
        return listOfNotNull(call, name, place).joinToString(" · ")
    }

    /**
     * onChange (main thread) gets Now Playing now and whenever it changes:
     * the channel, the talker and their QRZ details, the connection, TX.
     */
    fun watch(onChange: (NowPlaying?) -> Unit): Watch = follow({ nowPlaying()?.let(::key) }, { onChange(nowPlaying()) })

    /** onChange (main thread) runs whenever the channel list or the connected channel changes. */
    fun watchChannels(onChange: () -> Unit): Watch =
        follow({ items().map { "${it.key}|${it.title}|${it.subtitle}|${it.playing}" } }, { onChange() })

    private fun key(n: NowPlaying) = listOf(
        n.key, n.title, n.artist, n.connected, n.transmitting, n.call, n.name, n.qth, n.onAir, n.connecting, n.problem, n.muted,
        n.photo?.let { it in org.wonderly.omnivox.qrz.ImageCache.images },
    )

    /**
     * Polls read four times a second and acts when it changes. Not
     * snapshotFlow: the talker is set from the network threads, and
     * Compose only tells snapshot observers about those writes while it
     * draws frames, so with the phone's screen off in the car the car's
     * Now Playing froze on a station from minutes before (2026-12-20).
     */
    private fun follow(read: () -> Any?, act: () -> Unit): Watch {
        val scope = MainScope()
        scope.launch(Dispatchers.Main) {
            var last: Any? = Unread
            while (isActive) {
                val now = read()
                if (now != last) {
                    last = now
                    act()
                }
                delay(POLL_MS)
            }
        }
        return Watch { scope.cancel() }
    }

    private object Unread
    private const val POLL_MS = 250L

    /**
     * The play/pause button (or play, pause, stop: cars and headsets send
     * any of them for the one button). source names it, for the log.
     * mayStart false (Android Auto's play and stop): it can only stop a
     * transmission or unmute, never transmit, connect or disconnect:
     * Android Auto sends play by itself after a channel is picked, and that
     * keyed the microphone (2026-12-23).
     * Returns what it did, or null when it was refused or did nothing.
     */
    fun button(source: String, mayStart: Boolean = true): String? {
        val s = state
        val session = s.session?.takeIf { it.isActive }
        val tx = session?.transmitting == true
        val since = routeChangedAt?.elapsedNow()?.inWholeMilliseconds
        if (!tx && since != null && since < ROUTE_SETTLE_MS) {
            println("${clockTime()} car $source refused: ${since} ms after the audio device changed")
            return null
        }
        val did = when {
            tx -> {
                session.stopTransmit()
                "stop transmitting"
            }
            buttonMode == ButtonMode.MUTE -> {
                // Android Auto's play only unmutes: it sends play by itself.
                if (!mayStart && !Settings.muted) {
                    println("${clockTime()} car $source ignored: already unmuted")
                    return null
                }
                Settings.muted = !Settings.muted
                if (Settings.muted) "mute" else "unmute"
            }
            !mayStart -> {
                println("${clockTime()} car $source ignored: only pause transmits, connects or disconnects")
                return null
            }
            buttonMode == ButtonMode.CONNECT -> {
                if (session != null) {
                    s.disconnect()
                    "disconnect"
                } else {
                    // The channel last picked or connected, as MSeven's
                    // connects the one shown. Cars send play by themselves
                    // as they connect: the settle time above refuses those.
                    val c = s.selected ?: s.channels.firstOrNull()
                    if (c == null) {
                        println("${clockTime()} car $source ignored: no channel to connect")
                        return null
                    }
                    play(c.key)?.let { why ->
                        println("${clockTime()} car $source: cannot connect ${c.name}: $why")
                        return null
                    }
                    Settings.muted = false
                    "connect ${c.title.ifBlank { c.name }}"
                }
            }
            // PTT: never connects; the operator picks a channel.
            session == null -> {
                println("${clockTime()} car $source ignored: not connected; pick a channel to connect")
                return null
            }
            session.canTransmit -> {
                session.startTransmit()
                keyedAt = clock.markNow()
                Settings.muted = false
                "transmit"
            }
            else -> {
                println("${clockTime()} car $source: cannot transmit (${session.statusText})")
                return null
            }
        }
        println("${clockTime()} car $source: $did")
        return did
    }

    /** A station heard on the connected channel, newest first, for the car's Heard list. */
    class Heard(
        val call: String,
        val name: String?,
        val qth: String?,
        val grid: String?,
        /** When, as the channel's log shows it. */
        val at: String,
        val channel: String,
        val photo: String?,
        /** Talking now. */
        val onAir: Boolean,
    ) {
        val line1: String get() = listOfNotNull(call, name).joinToString(" - ")
        val line2: String get() = listOfNotNull(qth, at).joinToString(" · ")
        fun photoBytes(): ByteArray? = photo?.let { org.wonderly.omnivox.qrz.ImageCache.bytes(it) }
    }

    private fun callOf(t: Talker) = t.user?.callsign ?: t.qrz?.call ?: t.callsign ?: t.who

    /** The stations heard on the connected channel, newest first, each callsign once. */
    fun heard(): List<Heard> {
        val session = state.session?.takeIf { it.isActive } ?: return emptyList()
        val talking = session.talker
        return session.lastHeard.toList().distinctBy(::callOf).map { t ->
            Heard(
                callOf(t), t.qrz?.name?.takeIf { it.isNotBlank() } ?: t.user?.name,
                t.qrz?.qth?.takeIf { it.isNotBlank() }, t.qrz?.grid?.takeIf { it.isNotBlank() },
                t.at, session.channel.title.ifBlank { session.channel.name },
                t.qrz?.image?.also { org.wonderly.omnivox.qrz.ImageCache.load(it) },
                talking != null && callOf(talking) == callOf(t),
            )
        }
    }

    /** Received audio muted (the phone's Mute). */
    var muted: Boolean
        get() = Settings.muted
        set(v) { Settings.muted = v }

    /** What the play/pause button does (MSeven's three modes); see [button]. */
    enum class ButtonMode(val key: String, val label: String, val detail: String) {
        TRANSMIT("transmit", "PTT (Transmit)", "Press to talk, press again to stop"),
        CONNECT("connect", "Connect/Disconnect", "Connects the last channel, or disconnects"),
        MUTE("mute", "Mute/Unmute", "Mutes or unmutes received audio"),
    }

    var buttonMode: ButtonMode
        get() = ButtonMode.entries.firstOrNull { it.key == Settings.carButton } ?: ButtonMode.TRANSMIT
        set(v) { Settings.carButton = v.key }

    /** The next mode, as MSeven's car Settings row cycles them. */
    fun cycleButtonMode(): ButtonMode {
        val all = ButtonMode.entries
        buttonMode = all[(all.indexOf(buttonMode) + 1) % all.size]
        println("${clockTime()} car: play button mode ${buttonMode.label}")
        return buttonMode
    }

    /** The connected channel's name, or null. */
    fun connectedChannel(): String? = state.session?.takeIf { it.isActive }?.channel?.let { it.title.ifBlank { it.name } }

    /** Disconnects the channel (the car's Disconnect); false if none was connected. */
    fun disconnect(): Boolean {
        if (state.session?.isActive != true) return false
        println("${clockTime()} car: disconnect")
        state.disconnect()
        return true
    }

    /** Callsigns logged to QRZ from the car or phone this run, and those being logged. */
    private val logged = mutableSetOf<String>()
    private val logging = mutableSetOf<String>()

    fun isLogged(call: String) = call.uppercase() in logged
    fun isLogging(call: String) = call.uppercase() in logging

    /** Can log at all: a QRZ Logbook key is saved. */
    val canLog: Boolean get() = org.wonderly.omnivox.qrz.Qrz.logbookCall != null

    /**
     * Logs a contact with call (heard on the connected channel) to the QRZ
     * logbook, as the station card's button does, no comment. done (main
     * thread) gets null when logged, else why not. Once per callsign per run.
     */
    fun log(call: String, done: (String?) -> Unit) {
        val key = call.uppercase()
        val session = state.session?.takeIf { it.isActive }
        when {
            key in logged -> return done(null)
            key in logging -> return done("Already logging $call.")
            session == null -> return done("Connect a channel first.")
            !canLog -> return done("Add your QRZ Logbook API key in Omnivox Settings on your phone.")
        }
        session!!
        val t = session.lastHeard.firstOrNull { callOf(it).equals(call, ignoreCase = true) }
        val adif = org.wonderly.omnivox.qrz.Adif.contact(call, session.station.callsign, session.channel.protocol,
            session.channel.name, "", t?.qrz)
        logging += key
        println("${clockTime()} car: logging $call to QRZ")
        org.wonderly.omnivox.qrz.Qrz.logContact(adif) { err ->
            logging -= key
            if (err == null) logged += key
            done(err)
        }
    }

    /**
     * onChange (main thread) runs whenever anything the car's tabs show
     * changes: the channels, the connection, who was heard and their QRZ
     * details, mute, the button's mode, what is logged.
     */
    fun watchScreens(onChange: () -> Unit): Watch = follow({
        listOf(
            items().map { "${it.key}|${it.title}|${it.subtitle}|${it.playing}" },
            heard().map { "${it.call}|${it.name}|${it.qth}|${it.at}|${it.onAir}|${it.photo?.let { p -> p in org.wonderly.omnivox.qrz.ImageCache.images }}" },
            nowPlaying()?.let(::key), muted, buttonMode, logged.toList(), logging.toList(), canLog,
        )
    }, { onChange() })

    /** Next (+1) or previous (-1) channel; connects it if a channel was connected. */
    fun step(by: Int) {
        val s = state
        val list = s.channels
        if (list.isEmpty()) return
        val cur = s.session?.takeIf { it.isActive }?.channel ?: s.selected
        val i = list.indexOfFirst { it.key == cur?.key }
        val next = list[((if (i < 0) 0 else i + by) % list.size + list.size) % list.size]
        if (s.session?.isActive == true && s.session?.transmitting != true) play(next.key) else s.selected = next
    }
}
