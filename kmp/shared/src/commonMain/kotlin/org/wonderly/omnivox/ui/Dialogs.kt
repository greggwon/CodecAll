package org.wonderly.omnivox.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import org.wonderly.omnivox.AppState
import org.wonderly.omnivox.Channel
import org.wonderly.omnivox.Protocol
import org.wonderly.omnivox.qrz.Qrz
import org.wonderly.omnivox.Secrets
import org.wonderly.omnivox.Settings
import org.wonderly.omnivox.lookup.P25Hosts

/** Who we are, and how received audio sounds. */
@Composable
fun SettingsDialog(state: AppState, onDismiss: () -> Unit) {
    val s = state.station
    var call by remember { mutableStateOf(s.callsign) }
    var dmr by remember { mutableStateOf(if (s.dmrID == 0L) "" else s.dmrID.toString()) }
    var nxdn by remember { mutableStateOf(if (s.nxdnID == 0L) "" else s.nxdnID.toString()) }
    var location by remember { mutableStateOf(s.location) }
    var qrzUser by remember { mutableStateOf(Qrz.username) }
    var qrzPassword by remember { mutableStateOf("") }
    var qrzKey by remember { mutableStateOf("") }
    val hadPassword = remember { Qrz.hasSavedPassword() }
    val hadKey = remember { Qrz.hasSavedApiKey() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Station", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(
                    call, { call = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '/' } }, Modifier.fillMaxWidth(),
                    label = { Text("Callsign") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                NumberField(dmr, { dmr = it }, "DMR ID", "DMR login; P25 transmits it as your source ID")
                NumberField(nxdn, { nxdn = it }, "NXDN ID", null)
                OutlinedTextField(location, { location = it }, Modifier.fillMaxWidth(), label = { Text("EchoLink location") }, singleLine = true)
                HorizontalDivider()
                Text("QRZ.com", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(
                    "Transmitting needs a QRZ.com account for your callsign: your QRZ login or your Logbook API key. " +
                        "The login also shows heard stations' QRZ details and photos; the API key logs contacts.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    qrzUser, { qrzUser = it.trim() }, Modifier.fillMaxWidth(), label = { Text("QRZ username") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                OutlinedTextField(
                    qrzPassword, { qrzPassword = it }, Modifier.fillMaxWidth(), label = { Text("QRZ password") }, singleLine = true,
                    placeholder = { if (hadPassword) Text("Saved — type to change") },
                    visualTransformation = PasswordVisualTransformation(),
                )
                OutlinedTextField(
                    qrzKey, { qrzKey = it.trim() }, Modifier.fillMaxWidth(), label = { Text("QRZ Logbook API key") }, singleLine = true,
                    placeholder = { if (hadKey) Text("Saved — type to change") },
                    visualTransformation = PasswordVisualTransformation(),
                    supportingText = { Text("From your QRZ logbook's Settings page. Saved in the system password store.") },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = !Qrz.checking,
                        onClick = {
                            Qrz.signIn(
                                qrzUser,
                                qrzPassword.ifEmpty { if (hadPassword && qrzUser == Qrz.username) Qrz.savedPassword() ?: "" else "" },
                                qrzKey.ifEmpty { if (hadKey) Qrz.savedApiKey() ?: "" else "" },
                            ) {}
                        },
                    ) { Text(if (Qrz.checking) "Checking…" else "Sign in") }
                    if (Qrz.loginCall != null || Qrz.logbookCall != null) TextButton(onClick = { Qrz.signOut() }) { Text("Sign out") }
                }
                val qrzState = when {
                    Qrz.message.isNotEmpty() -> Qrz.message
                    Qrz.loginCall != null || Qrz.logbookCall != null ->
                        listOfNotNull(Qrz.loginCall?.let { "Signed in as $it." }, Qrz.logbookCall?.let { "Logbook: $it." }).joinToString(" ")
                    else -> "Not signed in."
                }
                Text(qrzState, style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                Text("Received audio", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text("Volume boost: ${Settings.outGainDB.roundToInt()} dB", style = MaterialTheme.typography.bodyMedium)
                Slider(Settings.outGainDB.toFloat(), { Settings.outGainDB = it.toDouble() }, valueRange = 0f..24f, steps = 23)
                Toggle("Mute", Settings.muted) { Settings.muted = it }
                Toggle("Cut rumble (180 Hz high-pass)", Settings.outHighPass) { Settings.outHighPass = it }
                Toggle("Reduce boominess (250 Hz cut)", Settings.outLowMidCut) { Settings.outLowMidCut = it }
                Toggle("Soften hiss (3 kHz low-pass)", Settings.outLowPass) { Settings.outLowPass = it }
                HorizontalDivider()
                Text("Transmit audio", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Toggle("Cut rumble (200 Hz high-pass)", Settings.txHighPass) { Settings.txHighPass = it }
                Toggle("Reduce boominess (350 Hz cut)", Settings.txLowMidCut) { Settings.txLowMidCut = it }
                Toggle("Even out loud peaks (compressor)", Settings.txCompressor) { Settings.txCompressor = it }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                state.updateStation(s.copy(callsign = call.trim(), dmrID = dmr.toLongOrNull() ?: 0, nxdnID = nxdn.toLongOrNull() ?: 0, location = location.trim()))
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Toggle(label: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(value, set)
    }
}

@Composable
private fun NumberField(value: String, set: (String) -> Unit, label: String, help: String?) {
    OutlinedTextField(
        value, { set(it.filter(Char::isDigit)) }, Modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true,
        supportingText = help?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

/** Adds a channel (original null: from a preset or from scratch) or edits one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelEditor(
    original: Channel?,
    password: String,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onSave: (Channel, String) -> Unit,
) {
    val start = original ?: Channel.presets.first().second
    var protocol by remember { mutableStateOf(start.protocol) }
    var id by remember { mutableStateOf(start.id) }
    var title by remember { mutableStateOf(start.title) }
    var host by remember { mutableStateOf(start.host) }
    var port by remember { mutableStateOf(start.port.toString()) }
    var talkgroup by remember { mutableStateOf(if (start.talkgroup == 0L) "" else start.talkgroup.toString()) }
    var module by remember { mutableStateOf(start.module) }
    var note by remember { mutableStateOf<String?>(null) }
    var secret by remember { mutableStateOf(password) }

    fun from(c: Channel) {
        protocol = c.protocol; id = c.id; title = c.title; host = c.host; port = c.port.toString()
        talkgroup = if (c.talkgroup == 0L) "" else c.talkgroup.toString(); module = c.module
    }

    // A P25 reflector is chosen by host and port only: follow the number.
    LaunchedEffect(protocol, id) {
        if (protocol != Protocol.P25) { note = null; return@LaunchedEffect }
        val n = id.trim().toIntOrNull() ?: return@LaunchedEffect
        val found = P25Hosts.lookup(n)
        if (found != null) {
            host = found.host
            port = found.port.toString()
            note = "Reflector $n is ${found.host}:${found.port} (Pi-Star P25 list)."
        } else {
            note = "Reflector $n is not in the Pi-Star P25 list; set the host and port yourself."
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (original == null) "Add channel" else "Edit channel") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (original == null) {
                    Choice("Start from", Channel.presets.map { it.first }, null) { i -> from(Channel.presets[i].second) }
                }
                Choice("Network", Protocol.entries.map { it.label + if (it.ported) "" else " (coming soon)" }, Protocol.entries.indexOf(protocol)) { i ->
                    val p = Protocol.entries[i]
                    if (p != protocol) {
                        protocol = p; host = p.defaultHost; port = p.defaultPort.toString()
                    }
                }
                if (protocol == Protocol.DMR) {
                    NumberField(talkgroup, { talkgroup = it }, "Talkgroup", null)
                } else {
                    OutlinedTextField(id, { id = it }, Modifier.fillMaxWidth(), label = { Text(protocol.idLabel) }, singleLine = true)
                }
                if (protocol == Protocol.DSTAR) {
                    OutlinedTextField(module, { module = it.uppercase().take(1) }, Modifier.fillMaxWidth(), label = { Text("Module (A-Z)") }, singleLine = true)
                }
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Name (optional)") }, singleLine = true)
                Row {
                    OutlinedTextField(host, { host = it.trim() }, Modifier.weight(1f), label = { Text("Host") }, singleLine = true)
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        port, { port = it.filter(Char::isDigit) }, Modifier.width(96.dp), label = { Text("Port") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
                if (protocol.needsPassword) {
                    OutlinedTextField(
                        secret, { secret = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(if (protocol == Protocol.DMR) "Hotspot password" else "EchoLink password") },
                        supportingText = {
                            Text(
                                if (Secrets.available) "Saved in the system password store; sent only to this host."
                                else "No password store here: kept until you quit Omnivox."
                            )
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("Delete channel", color = Failed) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val base = original ?: Channel(protocol, id)
                onSave(base.copy(
                    protocol = protocol, id = id.trim(), title = title.trim(), host = host,
                    port = port.toIntOrNull() ?: protocol.defaultPort, talkgroup = talkgroup.toLongOrNull() ?: 0,
                    module = module.ifBlank { "A" },
                ), if (protocol.needsPassword) secret else "")
            }) { Text(if (original == null) "Add" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choice(label: String, options: List<String>, selected: Int?, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var shown by remember(selected) { mutableStateOf(selected?.let { options[it] } ?: "") }
    ExposedDropdownMenuBox(open, { open = it }) {
        OutlinedTextField(
            shown, {}, Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            readOnly = true, label = { Text(label) }, singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
        )
        ExposedDropdownMenu(open, { open = false }) {
            options.forEachIndexed { i, o ->
                DropdownMenuItem(text = { Text(o) }, onClick = { shown = o; open = false; onPick(i) })
            }
        }
    }
}
