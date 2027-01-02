package org.wonderly.omnivox.ui

import androidx.compose.foundation.clickable

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Tab
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import org.wonderly.omnivox.AppState
import org.wonderly.omnivox.HardwarePtt
import org.wonderly.omnivox.Settings
import org.wonderly.omnivox.Channel
import org.wonderly.omnivox.Session
import org.wonderly.omnivox.Talker

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelScreen(
    state: AppState,
    c: Channel,
    modifier: Modifier,
    onBack: (() -> Unit)?,
    onEdit: () -> Unit,
    onSettings: () -> Unit,
) {
    val session = state.sessionFor(c)
    var card by remember { mutableStateOf<Talker?>(null) }
    card?.let { t -> if (session != null) StationCard(t, session) { card = null } }
    // Phones (and 4-inch network radios), or large text, which makes any
    // screen small for it: everything above the tabs shrinks so Last heard
    // gets room. Tablets and desktop windows keep the big layout.
    val win = LocalWindowInfo.current.containerSize
    val compact = with(LocalDensity.current) {
        win.height.toDp() / fontScale < 640.dp || win.width.toDp() / fontScale < 600.dp
    }
    Scaffold(
        modifier,
        topBar = {
            TopAppBar(
                // Compact: as tall as its two title lines, not Material's 64 dp.
                expandedHeight = if (compact) 48.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Channels") }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // The subtitle already names the network.
                        if (!compact || c.title.isBlank()) {
                            ProtocolBadge(c.protocol)
                            Spacer(Modifier.width(10.dp))
                        }
                        Column {
                            Text(
                                c.title.ifBlank { c.name }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = if (compact) MaterialTheme.typography.titleMedium else LocalTextStyle.current,
                            )
                            if (c.title.isNotBlank()) {
                                Text(c.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                },
                actions = {
                    // Compact and connected: Stop takes Edit's place (edit after stopping).
                    val stop = compact && session?.status == Session.Status.CONNECTED
                    if (stop) {
                        IconButton(onClick = { state.disconnect() }) { Icon(StopIcon, "Disconnect") }
                    }
                    MuteButton()
                    if (!stop) IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "Edit channel") }
                    if (onBack != null) IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Settings") }
                },
            )
        },
        // Keep clear of the camera housing and rounded corners as well as the
        // system bars (the default): on some iPhones it sits over the top right.
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        val dir = LocalLayoutDirection.current
        // Upright, what the side insets keep clear of (the camera housing and
        // what hangs down beside it) is only at the top: the connection and
        // the station talking step in from it, and everything below them has
        // the full width. Sideways the housing runs the whole height, so it
        // all steps in.
        val upright = win.height > win.width
        val startInset = padding.calculateStartPadding(dir)
        // At least the fixed reserve, for a bar the system doesn't report.
        val endInset = maxOf(padding.calculateEndPadding(dir), if (upright) topEndReserve else 0.dp)
        val gap = if (compact) 4.dp else 12.dp
        // The connection, the station talking and Push to Talk stay put; only
        // Last heard (and the details after it) scrolls, under them.
        Column(
            Modifier.fillMaxSize().padding(
                start = (if (upright) 0.dp else startInset) + 16.dp, end = (if (upright) 0.dp else endInset) + 16.dp,
                top = padding.calculateTopPadding() + if (compact) 0.dp else 4.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(gap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(start = if (upright) startInset else 0.dp, end = if (upright) endInset else 0.dp),
                verticalArrangement = Arrangement.spacedBy(gap),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Compact screens: once connected, the station panel and the audio
                // say so; Disconnect is the stop button in the top bar.
                if (!compact || session?.status != Session.Status.CONNECTED) ConnectionBar(state, c, session, compact)
                NowTalking(session, compact) { card = it }
            }
            session?.voiceNote?.let { note ->
                Text(note, Wide, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            PushToTalk(session, compact)
            // Last heard and the protocol details share the rest, as tabs.
            var tab by rememberSaveable { mutableStateOf(0) }
            SecondaryTabRow(selectedTabIndex = tab, modifier = Wide) {
                // Compact: a shorter tab row than Material's 48 dp.
                val tabH = if (compact) Modifier.height(28.dp) else Modifier
                Tab(tab == 0, onClick = { tab = 0 }, tabH, text = { Text("Last heard") })
                Tab(tab == 1, onClick = { tab = 1 }, tabH, text = { Text("Details") })
            }
            // The newest station goes in at the top, but a lazy list keeps the
            // row that was showing in view, which leaves the newcomer just out
            // of sight above. Always go back to the top: when a station keys
            // up, at the end of its over, and on a new connection.
            val list = rememberLazyListState()
            val newest = session?.lastHeard?.firstOrNull()
            val over = session?.talker == null
            LaunchedEffect(session, newest, over, tab) {
                if (tab == 0) list.animateScrollToItem(0)
            }
            LazyColumn(
                Wide.weight(1f),
                state = list,
                contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (tab == 0) {
                    val heard = session?.lastHeard.orEmpty()
                    if (session == null || heard.isEmpty()) {
                        item {
                            Text(
                                if (session?.status == Session.Status.CONNECTED) "No one yet" else "Not connected",
                                Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        items(heard, key = { it.hashCode() }) { HeardRow(it, session, compact) { card = it } }
                    }
                } else {
                    item { Details(c, session) }
                }
            }
        }
    }
}

private val Wide = Modifier.fillMaxWidth().widthIn(max = 640.dp)

/**
 * Room kept clear at the right of the top section (the connection and the
 * station talking) when upright, for a bar some phones show at the top
 * right over the app without reporting it as safe area (the iPhone Duo);
 * the iOS entry point sets it on those models only.
 */
var topEndReserve = 0.dp

/** A filled square: stop listening (Disconnect). */
private val StopIcon: ImageVector by lazy {
    materialIcon(name = "Filled.Stop") {
        materialPath {
            moveTo(6f, 6f)
            horizontalLineTo(18f)
            verticalLineTo(18f)
            horizontalLineTo(6f)
            close()
        }
    }
}

@Composable
private fun Card(compact: Boolean = false, content: @Composable () -> Unit) {
    Box(Wide.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(if (compact) 10.dp else 16.dp)) {
        content()
    }
}

@Composable
private fun ConnectionBar(state: AppState, c: Channel, session: Session?, compact: Boolean) {
    Card(compact) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (session != null) StatusDot(session) else Box(Modifier.size(10.dp).clip(CircleShape).background(Color.Gray))
            Spacer(Modifier.width(10.dp))
            val blocked = state.cannotConnect(c)
            Text(
                session?.statusText ?: blocked ?: "Not connected",
                Modifier.weight(1f),
                style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                color = if (session?.status == Session.Status.FAILED) Failed else MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(8.dp))
            val pad = if (compact) PaddingValues(horizontal = 12.dp, vertical = 4.dp) else ButtonDefaults.ContentPadding
            if (session?.isActive == true) {
                OutlinedButton(onClick = { state.disconnect() }, contentPadding = pad) { Text("Disconnect") }
            } else {
                Button(onClick = { state.connect(c) }, enabled = blocked == null, contentPadding = pad) { Text("Connect") }
            }
        }
    }
}

/** Seconds since t started, ticking. */
@Composable
private fun elapsed(t: Talker): Int = elapsedSince(t.started)

@Composable
private fun elapsedSince(mark: TimeSource.Monotonic.ValueTimeMark): Int {
    var s by remember(mark) { mutableStateOf(mark.elapsedNow().inWholeSeconds.toInt()) }
    LaunchedEffect(mark) {
        while (true) {
            delay(250)
            s = mark.elapsedNow().inWholeSeconds.toInt()
        }
    }
    return s
}

private fun mmss(s: Int) = "${s / 60}:${(s % 60).toString().padStart(2, '0')}"

@Composable
private fun NowTalking(session: Session?, compact: Boolean, onOpen: (Talker) -> Unit) {
    val callSize = if (compact) 24.sp else 40.sp
    val photoSize = if (compact) 60.dp else 88.dp
    // After the end of a transmission the last talker stays up, marked as
    // ended, so there's time to read who it was.
    val live = session?.talker
    val t = live ?: session?.lastHeard?.firstOrNull()?.takeIf { session.status == Session.Status.CONNECTED }
    val txAt = session?.txStarted
    BoxWithConstraints(
        // As tall as what it shows (a floor keeps it from jumping between
        // Listening and a talker), not a fixed block with space above and below.
        Wide.heightIn(min = if (compact) 72.dp else 112.dp).clip(RoundedCornerShape(if (compact) 16.dp else 20.dp))
            .clickable(enabled = t != null && txAt == null) { t?.let(onOpen) }
            .background(
                when {
                    txAt != null -> Failed.copy(alpha = 0.16f)
                    live != null -> Talking.copy(alpha = 0.16f)
                    else -> MaterialTheme.colorScheme.surfaceContainer
                }
            )
            .padding(horizontal = if (compact) 12.dp else 18.dp, vertical = if (compact) 6.dp else 12.dp),
    ) {
        if (txAt != null) {
            // Your own audio on the received audio's scale: the same graph and
            // meter on the callsign row, fed by the microphone, and this
            // transmission's level chip, like the ones in Last heard.
            val mic = session!!.mic
            Column(Modifier.align(Alignment.CenterStart)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("ON AIR", color = Failed, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        mmss(elapsedSince(txAt)), fontFamily = FontFamily.Monospace,
                        color = Failed, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                    )
                    Spacer(Modifier.weight(1f))
                    LevelChip(session.txLevels?.summary, width = if (compact) 120.dp else 150.dp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(session.station.callsign, fontSize = callSize, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
                    if (mic != null) {
                        AfDisplay(mic, { mic.levelDBFS() }, Modifier.weight(1f).height(if (compact) 30.dp else 40.dp))
                    }
                }
            }
        } else if (t == null) {
            Text(
                when (session?.status) {
                    Session.Status.CONNECTED -> "Listening"
                    Session.Status.CONNECTING -> "Connecting…"
                    else -> "Not connected"
                },
                Modifier.align(Alignment.Center),
                style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val u = t.user
            val q = t.qrz
            val call = u?.callsign ?: q?.call ?: t.callsign
            val photo = q?.image
            // The AF meter and graph sit on the callsign's row, in the space to
            // its right; the rows below keep the full width. The right edge stays
            // clear of the photo, and of the timer when it's up there (on
            // compact screens it's on the ID line instead).
            val endPad = when {
                photo != null -> photoSize + 12.dp
                compact -> 0.dp
                else -> 64.dp
            }
            val timer = @Composable { m: Modifier ->
                if (live != null) {
                    Text("● " + mmss(elapsed(t)), m, fontFamily = FontFamily.Monospace, color = Talking, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                } else {
                    Text("ended · " + mmss(t.seconds), m, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                }
            }
            Column(Modifier.align(Alignment.CenterStart).padding(end = endPad)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        call ?: t.who, fontSize = if (call != null) callSize else if (compact) 20.sp else 24.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
                    AfDisplay(session!!, Modifier.weight(1f).height(if (compact) 30.dp else 40.dp))
                }
                val about = listOf(u?.name?.ifEmpty { null } ?: q?.name ?: "", u?.place?.ifEmpty { null } ?: q?.qth ?: "")
                    .filter { it.isNotEmpty() }.joinToString(" · ")
                if (about.isNotEmpty()) {
                    Text(about, style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val whoLine = call != null && call != t.who
                if (compact) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (whoLine) t.who else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        timer(Modifier)
                    }
                } else if (whoLine) {
                    Text(t.who, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (photo != null) {
                CachedImage(
                    photo, Modifier.align(if (compact) Alignment.CenterEnd else Alignment.BottomEnd).size(photoSize).clip(RoundedCornerShape(12.dp)),
                )
            }
            if (!compact) timer(Modifier.align(Alignment.TopEnd))
        }
    }
}

@Composable
private fun PushToTalk(session: Session?, compact: Boolean) {
    // The radio's own PTT button takes the big button's place: nothing shown.
    val onScreen = !HardwarePtt.present || Settings.screenPtt
    val can = session?.canTransmit == true
    val tx = session?.transmitting == true
    val bg = when {
        tx -> Failed
        can -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fg = when {
        tx -> Color.White
        can -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    }
    val button = @Composable {
        Box(
            Modifier.size(if (compact) 64.dp else 132.dp).clip(CircleShape).background(bg)
                .then(
                    if (can && session != null) Modifier.pointerInput(session) {
                        detectTapGestures(onPress = {
                            session.startTransmit()
                            tryAwaitRelease()
                            session.stopTransmit()
                        })
                    } else Modifier
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Mic, "Push to talk", Modifier.size(if (compact) 30.dp else 52.dp), tint = fg)
        }
    }
    val words = @Composable {
        // Your last transmission's levels, to set against the stations heard.
        val last = session?.txLevels?.summary
        if (!tx && last != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Your level", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                LevelChip(last, width = if (compact) 120.dp else 150.dp)
            }
            Spacer(Modifier.height(4.dp))
        }
        Text(
            when {
                tx -> "Transmitting · release to stop"
                session?.txError != null -> session.txError!!
                session?.txNeeds != null -> session.txNeeds!!
                can -> "Hold to talk" + if (desktopKeys) " (or hold the space bar)" else ""
                else -> "Push to talk"
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (session?.txError != null && !tx) Failed else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    // Left or right handed (Settings): the button goes on that side.
    val right = Settings.pttOnRight
    if (!onScreen) {
        // The radio's PTT needs no room here: ON AIR above shows a
        // transmission. Only say why it can't transmit, when it can't.
        val why = session?.txError ?: session?.txNeeds
        if (why != null && !tx) {
            Text(
                why, Wide, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (session?.txError != null) Failed else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else if (compact) {
        Row(Wide, verticalAlignment = Alignment.CenterVertically) {
            if (!right) {
                button()
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f), horizontalAlignment = if (right) Alignment.End else Alignment.Start) { words() }
            if (right) {
                Spacer(Modifier.width(14.dp))
                button()
            }
        }
    } else {
        // At the screen's edge, not the content's (which stops at 640 dp), so
        // a thumb reaches it holding a tablet.
        Column(Modifier.fillMaxWidth(), horizontalAlignment = if (right) Alignment.End else Alignment.Start) {
            button()
            Spacer(Modifier.height(6.dp))
            words()
        }
    }
}

@Composable
private fun HeardRow(t: Talker, session: Session, compact: Boolean, onOpen: (Talker) -> Unit) {
    val live = session.talker === t
    val u = t.user
    val q = t.qrz
    val who = when {
        u != null -> "${u.callsign}  ${u.name}"
        q != null -> "${q.call}  ${q.name}"
        else -> t.who
    }
    val place = u?.place?.ifEmpty { null } ?: q?.qth ?: ""
    val whoText = @Composable { m: Modifier ->
        Text(
            who, m, style = MaterialTheme.typography.bodyMedium, fontWeight = if (live) FontWeight.SemiBold else FontWeight.Normal,
            color = if (live) Talking else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    val placeText = @Composable { m: Modifier ->
        Text(place, m, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    val duration = @Composable {
        Text(
            // Padded to "mm:ss" so the meters line up down the list.
            (if (live) mmss(elapsed(t)) else mmss(t.seconds)).padStart(5),
            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false,
        )
    }
    val row = Wide.clip(RoundedCornerShape(8.dp)).clickable { onOpen(t) }.padding(vertical = 2.dp)
    if (compact) {
        // Phones: callsign and name, the level chip and the transmission's
        // length on the first line; the QTH under them on its own line.
        Column(row) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                whoText(Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                LevelChip(t.levels.summary, width = 96.dp)
                Spacer(Modifier.width(6.dp))
                duration()
            }
            if (place.isNotEmpty()) placeText(Modifier)
        }
    } else {
        Row(row, verticalAlignment = Alignment.CenterVertically) {
            Text(t.at, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                whoText(Modifier)
                if (place.isNotEmpty()) placeText(Modifier)
            }
            duration()
            Spacer(Modifier.width(10.dp))
            LevelChip(t.levels.summary)
        }
    }
}

@Composable
private fun Details(c: Channel, session: Session?) {
    Card {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Detail("Host", if (c.host.isBlank()) "Looked up when connecting" else "${c.host}:${c.port}")
            Detail("Air interface", c.protocol.air)
            Detail("Network", c.protocol.transport)
            Detail("Framing", c.protocol.framing)
            Detail("Voice", c.protocol.voice)
            if (session != null) {
                HorizontalDivider()
                Detail("Packets", session.packets.toString())
                Detail("Voice frames", "${session.decodedFrames} decoded, ${session.concealedFrames} concealed")
                session.audioError?.let { Detail("Audio", it) }
            }
        }
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun EmptyChannel(modifier: Modifier, onAdd: () -> Unit) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No channel selected", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onAdd) { Text("Add a channel") }
        }
    }
}
