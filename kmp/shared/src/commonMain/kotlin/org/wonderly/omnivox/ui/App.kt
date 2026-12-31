package org.wonderly.omnivox.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.wonderly.omnivox.AppState
import org.wonderly.omnivox.Channel
import org.wonderly.omnivox.HardwarePtt
import org.wonderly.omnivox.SystemBack
import org.wonderly.omnivox.Protocol

/**
 * The whole app, on every platform: the channel list and the selected
 * channel side by side on a wide window, one at a time on a phone.
 */
@Composable
fun App(state: AppState = remember { org.wonderly.omnivox.AppModel.get() }) {
    HardwarePtt.state = state
    OmnivoxTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            var settings by remember { mutableStateOf(false) }
            var editing by remember { mutableStateOf<Channel?>(null) }
            var adding by remember { mutableStateOf(false) }
            // Add, step two: the details sheet for a new channel, from a template or a network.
            var draft by remember { mutableStateOf<Channel?>(null) }
            // Phone: whether the channel is open over the list.
            var showChannel by remember { mutableStateOf(false) }

            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 720.dp
                // Phone: Back from a channel returns to the list.
                SideEffect {
                    SystemBack.action = if (!wide && showChannel) ({ showChannel = false }) else null
                }
                val list = @Composable { modifier: Modifier ->
                    ChannelList(
                        state, modifier,
                        onOpen = { state.selected = it; showChannel = true },
                        onAdd = { adding = true },
                        onSettings = { settings = true },
                    )
                }
                val channel = @Composable { modifier: Modifier ->
                    val c = state.selected
                    if (c != null) {
                        ChannelScreen(
                            state, c, modifier,
                            onBack = if (wide) null else ({ showChannel = false }),
                            onEdit = { editing = c },
                            onSettings = { settings = true },
                        )
                    } else {
                        EmptyChannel(modifier, onAdd = { adding = true })
                    }
                }
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        list(Modifier.width(340.dp).fillMaxHeight())
                        VerticalDivider()
                        channel(Modifier.fillMaxSize())
                    }
                } else {
                    Box(Modifier.fillMaxSize()) {
                        if (showChannel && state.selected != null) channel(Modifier.fillMaxSize())
                        else list(Modifier.fillMaxSize())
                    }
                }
            }

            if (settings) {
                SettingsDialog(state, onDismiss = { settings = false })
            }
            if (adding) {
                AddChannelDialog(
                    onDismiss = { adding = false },
                    onTemplate = { t ->
                        adding = false
                        val c = copyOf(t)
                        // Complete templates go straight in; one that still needs a
                        // talkgroup (TGIF) or a password opens the details sheet.
                        if (c.missing() == null && (!c.protocol.needsPassword || state.password(c).isNotEmpty())) {
                            state.add(c)
                            showChannel = true
                        } else {
                            draft = c
                        }
                    },
                    onNetwork = { p ->
                        adding = false
                        draft = Channel(p, "", talkgroup = 0, module = "")
                    },
                )
            }
            draft?.let { d ->
                ChannelEditor(null, state.password(d), onDismiss = { draft = null }, draft = d) { c, password ->
                    state.add(c)
                    state.setPassword(c, password)
                    draft = null
                    showChannel = true
                }
            }
            editing?.let { c ->
                ChannelEditor(c, state.password(c), onDismiss = { editing = null }, onDelete = {
                    state.remove(c)
                    editing = null
                    showChannel = false
                }) { new, password ->
                    state.replace(c, new)
                    if (password != state.password(new)) state.setPassword(new, password)
                    editing = null
                }
            }
        }
    }
}
