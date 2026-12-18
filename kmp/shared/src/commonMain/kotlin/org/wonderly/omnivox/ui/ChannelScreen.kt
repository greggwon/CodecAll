package org.wonderly.omnivox.ui

import androidx.compose.foundation.clickable

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Tab
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import org.wonderly.omnivox.AppState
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
    Scaffold(
        modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Channels") }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProtocolBadge(c.protocol)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(c.title.ifBlank { c.name }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (c.title.isNotBlank()) {
                                Text(c.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                },
                actions = {
                    MuteButton()
                    IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "Edit channel") }
                    if (onBack != null) IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Settings") }
                },
            )
        },
    ) { padding ->
        // The connection, the station talking and Push to Talk stay put; only
        // Last heard (and the details after it) scrolls, under them.
        Column(
            Modifier.fillMaxSize().padding(
                start = 16.dp, end = 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ConnectionBar(state, c, session)
            NowTalking(session) { card = it }
            session?.voiceNote?.let { note ->
                Text(note, Wide, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            PushToTalk(session)
            // Last heard and the protocol details share the rest, as tabs.
            var tab by rememberSaveable { mutableStateOf(0) }
            SecondaryTabRow(selectedTabIndex = tab, modifier = Wide) {
                Tab(tab == 0, onClick = { tab = 0 }, text = { Text("Last heard") })
                Tab(tab == 1, onClick = { tab = 1 }, text = { Text("Details") })
            }
            LazyColumn(
                Wide.weight(1f),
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
                        items(heard, key = { it.hashCode() }) { HeardRow(it, session) { card = it } }
                    }
                } else {
                    item { Details(c, session) }
                }
            }
        }
    }
}

private val Wide = Modifier.fillMaxWidth().widthIn(max = 640.dp)

@Composable
private fun Card(content: @Composable () -> Unit) {
    Box(Wide.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp)) {
        content()
    }
}

@Composable
private fun ConnectionBar(state: AppState, c: Channel, session: Session?) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (session != null) StatusDot(session) else Box(Modifier.size(10.dp).clip(CircleShape).background(Color.Gray))
            Spacer(Modifier.width(10.dp))
            val blocked = state.cannotConnect(c)
            Text(
                session?.statusText ?: blocked ?: "Not connected",
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                color = if (session?.status == Session.Status.FAILED) Failed else MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(8.dp))
            if (session?.isActive == true) {
                OutlinedButton(onClick = { state.disconnect() }) { Text("Disconnect") }
            } else {
                Button(onClick = { state.connect(c) }, enabled = blocked == null) { Text("Connect") }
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
private fun NowTalking(session: Session?, onOpen: (Talker) -> Unit) {
    // After the end of a transmission the last talker stays up, marked as
    // ended, so there's time to read who it was.
    val live = session?.talker
    val t = live ?: session?.lastHeard?.firstOrNull()?.takeIf { session.status == Session.Status.CONNECTED }
    val txAt = session?.txStarted
    BoxWithConstraints(
        Wide.height(150.dp).clip(RoundedCornerShape(20.dp))
            .clickable(enabled = t != null && txAt == null) { t?.let(onOpen) }
            .background(
                when {
                    txAt != null -> Failed.copy(alpha = 0.16f)
                    live != null -> Talking.copy(alpha = 0.16f)
                    else -> MaterialTheme.colorScheme.surfaceContainer
                }
            )
            .padding(18.dp),
    ) {
        if (txAt != null) {
            Column(Modifier.align(Alignment.CenterStart)) {
                Text("ON AIR", color = Failed, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                Text(session!!.station.callsign, fontSize = 40.sp, fontWeight = FontWeight.Bold)
            }
            Text(
                mmss(elapsedSince(txAt)), Modifier.align(Alignment.TopEnd), fontFamily = FontFamily.Monospace,
                color = Failed, fontWeight = FontWeight.SemiBold,
            )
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
            // clear of the photo, or of the timer when there's no photo.
            val endPad = if (photo != null) 100.dp else 64.dp
            Column(Modifier.align(Alignment.CenterStart).padding(end = endPad)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        call ?: t.who, fontSize = if (call != null) 40.sp else 24.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(12.dp))
                    AfDisplay(session!!, Modifier.weight(1f).height(40.dp))
                }
                val about = listOf(u?.name?.ifEmpty { null } ?: q?.name ?: "", u?.place?.ifEmpty { null } ?: q?.qth ?: "")
                    .filter { it.isNotEmpty() }.joinToString(" · ")
                if (about.isNotEmpty()) {
                    Text(about, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (call != null && call != t.who) {
                    Text(t.who, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (photo != null) {
                CachedImage(photo, Modifier.align(Alignment.BottomEnd).size(88.dp).clip(RoundedCornerShape(12.dp)))
            }
            if (live != null) {
                Text(
                    "● " + mmss(elapsed(t)), Modifier.align(Alignment.TopEnd), fontFamily = FontFamily.Monospace,
                    color = Talking, fontWeight = FontWeight.SemiBold,
                )
            } else {
                Text(
                    "ended · " + mmss(t.seconds), Modifier.align(Alignment.TopEnd), fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PushToTalk(session: Session?) {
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
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(132.dp).clip(CircleShape).background(bg)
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
            Icon(Icons.Filled.Mic, "Push to talk", Modifier.size(52.dp), tint = fg)
        }
        Spacer(Modifier.height(6.dp))
        val mic = session?.mic
        if (tx && mic != null) {
            LevelMeter(mic.levelDBFS)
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
}

/** Microphone level, -60..0 dBFS; green to -12, amber to -3, red over. */
@Composable
private fun LevelMeter(dbfs: Double) {
    val f = ((dbfs + 60) / 60).coerceIn(0.0, 1.0).toFloat()
    val color = when {
        dbfs > -3 -> Failed
        dbfs > -12 -> Talking
        else -> Live
    }
    Box(Modifier.width(180.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Box(Modifier.fillMaxWidth(f).height(6.dp).background(color))
    }
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun HeardRow(t: Talker, session: Session, onOpen: (Talker) -> Unit) {
    val live = session.talker === t
    Row(Wide.clip(RoundedCornerShape(8.dp)).clickable { onOpen(t) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(t.at, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val u = t.user
            val q = t.qrz
            Text(
                when {
                    u != null -> "${u.callsign}  ${u.name}"
                    q != null -> "${q.call}  ${q.name}"
                    else -> t.who
                },
                style = MaterialTheme.typography.bodyMedium, fontWeight = if (live) FontWeight.SemiBold else FontWeight.Normal,
                color = if (live) Talking else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val place = u?.place?.ifEmpty { null } ?: q?.qth ?: ""
            if (place.isNotEmpty()) {
                Text(place, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(
            if (live) mmss(elapsed(t)) else mmss(t.seconds),
            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(10.dp))
        LevelChip(t.levels.summary)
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
