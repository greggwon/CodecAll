package org.wonderly.omnivox.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.wonderly.omnivox.AppState
import org.wonderly.omnivox.Channel
import org.wonderly.omnivox.Protocol
import org.wonderly.omnivox.Session

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelList(
    state: AppState,
    modifier: Modifier,
    onOpen: (Channel) -> Unit,
    onAdd: () -> Unit,
    onSettings: () -> Unit,
) {
    Scaffold(
        modifier,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Omnivox", fontWeight = FontWeight.SemiBold)
                        val call = state.station.callsign
                        Text(
                            if (call.isBlank()) "Set your callsign" else call,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    MuteButton()
                    IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Settings") }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd) { Icon(Icons.Filled.Add, "Add channel") }
        },
        // Keep clear of the camera housing and rounded corners too, not only the system bars.
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        val dir = LocalLayoutDirection.current
        LazyColumn(
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(dir) + 12.dp, end = padding.calculateEndPadding(dir) + 12.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 88.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(state.channels, key = { it.key }) { c ->
                ChannelRow(c, state.sessionFor(c), selected = state.selected?.key == c.key) { onOpen(c) }
            }
        }
    }
}

@Composable
private fun ChannelRow(c: Channel, session: Session?, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(bg).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProtocolBadge(c.protocol)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                c.title.ifBlank { c.name }, style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val talker = session?.talker
            val last = session?.lastHeard?.firstOrNull()?.takeIf { session.status == Session.Status.CONNECTED }
            Text(
                when {
                    talker != null -> "▶ " + (talker.user?.callsign ?: talker.who)
                    last != null -> "Last: " + (last.user?.callsign ?: last.who)
                    c.title.isNotBlank() -> c.name
                    else -> c.host.ifBlank { "Looked up when connecting" }
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (talker != null) Talking else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (session != null) {
            Spacer(Modifier.width(8.dp))
            StatusDot(session)
        }
    }
}

@Composable
fun ProtocolBadge(p: Protocol) {
    Box(
        Modifier.clip(RoundedCornerShape(8.dp)).background(p.color.copy(alpha = 0.18f))
            .padding(horizontal = 8.dp, vertical = 4.dp).width(52.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(p.label, color = p.color, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
fun StatusDot(session: Session) {
    val color = when {
        session.talker != null -> Talking
        session.status == Session.Status.CONNECTED -> Live
        session.status == Session.Status.CONNECTING -> Color.Gray
        session.status == Session.Status.FAILED -> Failed
        else -> Color.Transparent
    }
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
}
