package org.wonderly.omnivox.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.RadioButton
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
import org.wonderly.omnivox.audio.Tone
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import org.wonderly.omnivox.AppState
import org.wonderly.omnivox.Car
import org.wonderly.omnivox.Channel
import org.wonderly.omnivox.HardwarePtt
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
    val qrz = remember { QrzForm() }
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
                QrzSection(qrz, call)
                HorizontalDivider()
                Text("Received audio", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text("Volume boost: ${Settings.outGainDB.roundToInt()} dB", style = MaterialTheme.typography.bodyMedium)
                Slider(Settings.outGainDB.toFloat(), { Settings.outGainDB = it.toDouble() }, valueRange = 0f..30f, steps = 29)
                Toggle("Mute", Settings.muted) { Settings.muted = it }
                Toggle("Cut rumble (180 Hz high-pass)", Settings.outHighPass) { Settings.outHighPass = it }
                Toggle("Reduce boominess (250 Hz cut)", Settings.outLowMidCut) { Settings.outLowMidCut = it }
                Toggle("Soften hiss (3 kHz low-pass)", Settings.outLowPass) { Settings.outLowPass = it }
                Toggle("Even out loud and quiet (compressor)", Settings.outCompressor) { Settings.outCompressor = it }
                HorizontalDivider()
                Text("Transmit audio", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Toggle("Cut rumble (200 Hz high-pass)", Settings.txHighPass) { Settings.txHighPass = it }
                Toggle("Reduce boominess (350 Hz cut)", Settings.txLowMidCut) { Settings.txLowMidCut = it }
                val tone = Tone(Settings.txTone)
                Text(
                    if (tone.flat) "Tone: flat" else "Tone: lows ${dB(tone.lowsDB)}, highs ${dB(tone.highsDB)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Darker", style = MaterialTheme.typography.bodySmall)
                    Slider(Settings.txTone.toFloat(), { Settings.txTone = if (kotlin.math.abs(it) < 0.03f) 0.0 else it.toDouble() },
                        Modifier.weight(1f).padding(horizontal = 8.dp), valueRange = -1f..1f)
                    Text("Brighter", style = MaterialTheme.typography.bodySmall)
                }
                Toggle("Automatic level (AGC: speech -38 to -35 dB, peaks under -30)", Settings.txAgc) { Settings.txAgc = it }
                Toggle("Even out loud peaks (compressor)", Settings.txCompressor) { Settings.txCompressor = it }
                Text("Car and headset play/pause button", style = MaterialTheme.typography.bodyMedium)
                for (mode in Car.ButtonMode.entries) {
                    Row(Modifier.fillMaxWidth().clickable { Car.buttonMode = mode }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(Car.buttonMode == mode, { Car.buttonMode = mode })
                        Column {
                            Text(mode.label, style = MaterialTheme.typography.bodyMedium)
                            Text(mode.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (!HardwarePtt.present || Settings.screenPtt) {
                    // Left or right handed: which side the on-screen button sits on.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Push to Talk button on the", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        for ((right, name) in listOf(false to "Left", true to "Right")) {
                            Row(Modifier.clickable { Settings.pttOnRight = right }, verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(Settings.pttOnRight == right, { Settings.pttOnRight = right })
                                Text(name, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                if (HardwarePtt.supported) {
                    HorizontalDivider()
                    PttButtonSection()
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                state.updateStation(s.copy(callsign = call.trim(), dmrID = dmr.toLongOrNull() ?: 0, nxdnID = nxdn.toLongOrNull() ?: 0, location = location.trim()))
                // QRZ details typed but not yet checked with Sign in: check and save them now.
                qrz.submitIfChanged()
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A network radio's own PTT button: learn which key it sends. */
@Composable
private fun PttButtonSection() {
    Text("Radio PTT button", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    Text(
        "On radios with a PTT button (UNIWA, Inrico and others), hold it to talk. " +
            "If it doesn't work, press Learn and then the radio's PTT button.",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Key ${HardwarePtt.keyCode}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { HardwarePtt.learning = !HardwarePtt.learning }) {
            Text(if (HardwarePtt.learning) "Press the PTT button…" else "Learn")
        }
        TextButton(onClick = { HardwarePtt.resetKey() }) { Text("Reset") }
    }
    if (HardwarePtt.present) Toggle("Show the on-screen Push to Talk button too", Settings.screenPtt) { Settings.screenPtt = it }
    HardwarePtt.lastSeen?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

/** The QRZ part of Settings: what is typed while changing the sign-in. */
private class QrzForm {
    var editing by mutableStateOf(Qrz.loginCall == null && Qrz.logbookCall == null && !Qrz.checking)
    var user by mutableStateOf(Qrz.username)
    var password by mutableStateOf("")
    var key by mutableStateOf("")
    var submitted by mutableStateOf(false)

    /**
     * Checks the fields with QRZ and saves what works. A blank password or
     * key keeps the saved one (the password only for the same username).
     */
    fun submit() {
        submitted = true
        Qrz.signIn(
            user,
            password.ifEmpty { if (Qrz.passwordSaved && user.equals(Qrz.username, ignoreCase = true)) Qrz.savedPassword() ?: "" else "" },
            key.ifEmpty { if (Qrz.apiKeySaved) Qrz.savedApiKey() ?: "" else "" },
        ) { ok -> if (ok) { editing = false; password = ""; key = "" } }
    }

    fun submitIfChanged() {
        if (editing && (password.isNotEmpty() || key.isNotEmpty() || !user.equals(Qrz.username, ignoreCase = true))) submit()
    }
}

/** One credential's line: a mark, what it is, and its state. */
@Composable
private fun CredentialLine(ok: Boolean?, title: String, detail: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(
            when (ok) { true -> "✓"; false -> "✕"; null -> "–" },
            color = when (ok) { true -> Live; false -> Failed; null -> MaterialTheme.colorScheme.onSurfaceVariant },
            style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(24.dp),
        )
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * QRZ.com in Settings. Signed in: what is proven and saved (login, Logbook
 * API key), whether this station may transmit, Change and Sign out. Not
 * signed in, or changing: the username, password and key fields.
 */
@Composable
private fun QrzSection(form: QrzForm, callsign: String) {
    Text("QRZ.com", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    val loginLine: Pair<Boolean?, String> = when {
        Qrz.loginCall != null -> true to "Signed in as ${Qrz.loginCall}" +
            (if (Qrz.subscriber) " · XML subscriber" else " · no XML subscription (limited lookups)") +
            (if (Qrz.passwordSaved) " · password saved" else "")
        Qrz.loginError != null -> false to "${Qrz.loginError}" + if (Qrz.passwordSaved) " · password saved" else ""
        Qrz.passwordSaved -> null to "Password saved for ${Qrz.username}; not signed in yet"
        else -> null to "Not provided. Gives heard stations' QRZ details and photos."
    }
    val keyLine: Pair<Boolean?, String> = when {
        Qrz.logbookCall != null -> true to "Works for ${Qrz.logbookCall}'s logbook · key saved"
        Qrz.keyError != null -> false to "${Qrz.keyError}" + if (Qrz.apiKeySaved) " · key saved" else ""
        Qrz.apiKeySaved -> null to "Key saved; not checked yet"
        else -> null to "Not provided. Needed to log contacts to your QRZ logbook."
    }
    val signedIn = Qrz.loginCall != null || Qrz.logbookCall != null
    if (Qrz.checking) {
        Text("Checking with QRZ.com…", style = MaterialTheme.typography.bodyMedium)
    }
    if (!form.editing) {
        CredentialLine(loginLine.first, "QRZ login" + if (Qrz.username.isNotEmpty()) " (${Qrz.username})" else "", loginLine.second)
        CredentialLine(keyLine.first, "Logbook API key", keyLine.second)
        val tx = Qrz.txNeeds(callsign)
        CredentialLine(tx == null, "Transmit", tx ?: "Allowed for ${callsign.ifBlank { "your callsign" }}")
        Row {
            TextButton(onClick = { form.user = Qrz.username; form.password = ""; form.key = ""; form.editing = true }) {
                Text(if (signedIn || Qrz.passwordSaved || Qrz.apiKeySaved) "Change" else "Sign in")
            }
            if (signedIn || Qrz.passwordSaved || Qrz.apiKeySaved) TextButton(onClick = { Qrz.signOut() }) { Text("Sign out", color = Failed) }
        }
        return
    }
    Text(
        "Transmitting needs a QRZ.com account for your callsign: your QRZ login, your Logbook API key, or both. " +
            "The login shows heard stations' QRZ details and photos; the API key logs contacts.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        form.user, { form.user = it.trim() }, Modifier.fillMaxWidth(), label = { Text("QRZ username") }, singleLine = true,
        // Sent to QRZ exactly as typed: no forced capitals or autocorrect.
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
    )
    OutlinedTextField(
        form.password, { form.password = it }, Modifier.fillMaxWidth(), label = { Text("QRZ password") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        supportingText = {
            Text(if (Qrz.passwordSaved) "A password is saved for ${Qrz.username}. Leave blank to keep it." else "Saved in the system password store.")
        },
    )
    OutlinedTextField(
        form.key, { form.key = it.trim() }, Modifier.fillMaxWidth(), label = { Text("QRZ Logbook API key") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        supportingText = {
            Text(if (Qrz.apiKeySaved) "A key is saved. Leave blank to keep it." else "From your QRZ logbook's Settings page. Saved in the system password store.")
        },
    )
    if (form.submitted && !Qrz.checking) {
        if (Qrz.loginError != null) CredentialLine(false, "QRZ login", Qrz.loginError!!)
        if (Qrz.keyError != null) CredentialLine(false, "Logbook API key", Qrz.keyError!!)
    }
    Row {
        TextButton(enabled = !Qrz.checking, onClick = { form.submit() }) { Text(if (Qrz.checking) "Checking…" else "Sign in") }
        if (signedIn || Qrz.passwordSaved || Qrz.apiKeySaved) TextButton(onClick = { form.editing = false }) { Text("Cancel") }
    }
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

/**
 * What a channel still needs before it can connect, or null when it is
 * complete: the reflector, talkgroup, room or station, the module, the host.
 */
internal fun Channel.missing(): String? = when {
    protocol == Protocol.P25 && id.trim().toIntOrNull() == null -> "Enter the reflector number."
    protocol == Protocol.NXDN && id.trim().toIntOrNull()?.takeIf { it in 1..65535 } == null -> "Enter the talkgroup (1-65535)."
    protocol == Protocol.DMR && talkgroup <= 0 -> "Enter the talkgroup."
    protocol == Protocol.DSTAR && id.isBlank() -> "Enter the reflector (for example XRF458)."
    protocol == Protocol.DSTAR && module.trim().uppercase().firstOrNull() !in 'A'..'Z' -> "Enter the module letter (A-Z)."
    protocol == Protocol.ECHOLINK && id.isBlank() -> "Enter the station or node (for example W0FH-L)."
    protocol != Protocol.P25 && protocol != Protocol.ECHOLINK && host.isBlank() -> "Enter the host."
    else -> null
}

/** A new channel like [c], with its own key. */
internal fun copyOf(c: Channel) = Channel(c.protocol, c.id, c.host, c.port, c.talkgroup, c.module, c.title)

/** The settings a template brings, in one line: "talkgroup 9990 · 3104.master.brandmeister.network:54006". */
private fun summary(c: Channel): String {
    val what = when (c.protocol) {
        Protocol.DMR -> if (c.talkgroup > 0) "talkgroup ${c.talkgroup}" else "talkgroup: you choose"
        Protocol.DSTAR -> "${c.id} module ${c.module}"
        Protocol.YSF -> "room ${c.id}"
        else -> "${c.protocol.idLabel.lowercase()} ${c.id}"
    }
    val where = if (c.host.isBlank()) "host from the Pi-Star list" else "${c.host}:${c.port}"
    return "${c.protocol.label} $what · $where"
}

/**
 * The first step of adding a channel: a KCW template (added as it is, or
 * opened in the details sheet when it still needs a talkgroup or password),
 * or just a network, which always goes on to the details sheet.
 */
@Composable
fun AddChannelDialog(onDismiss: () -> Unit, onTemplate: (Channel) -> Unit, onNetwork: (Protocol) -> Unit) {
    var template by remember { mutableStateOf<Int?>(null) }
    var protocol by remember { mutableStateOf<Protocol?>(null) }
    val t = template?.let { Channel.presets[it].second }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add channel") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Start from a template, or choose a network and enter its details next.",
                    style = MaterialTheme.typography.bodyMedium)
                Choice("Start from", Channel.presets.map { it.first }, template) { i ->
                    template = i
                    protocol = Channel.presets[i].second.protocol
                }
                Choice("Network", Protocol.entries.map { it.label }, protocol?.let { Protocol.entries.indexOf(it) }) { i ->
                    val p = Protocol.entries[i]
                    if (p != protocol) { protocol = p; template = null }
                }
                if (t != null) {
                    Text(summary(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (protocol != null) {
                    Text("Next: the ${protocol!!.label} details (${protocol!!.idLabel.lowercase()}, host, port).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = t != null || protocol != null, onClick = {
                if (t != null) onTemplate(t) else protocol?.let(onNetwork)
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * The details sheet: edits [original], or with original null fills in a new
 * channel starting from [draft] (a template or a network's defaults).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelEditor(
    original: Channel?,
    password: String,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    draft: Channel? = null,
    onSave: (Channel, String) -> Unit,
) {
    val start = original ?: draft ?: Channel(Protocol.P25, "")
    var protocol by remember { mutableStateOf(start.protocol) }
    var id by remember { mutableStateOf(start.id) }
    var title by remember { mutableStateOf(start.title) }
    var host by remember { mutableStateOf(start.host) }
    var port by remember { mutableStateOf(start.port.toString()) }
    var talkgroup by remember { mutableStateOf(if (start.talkgroup == 0L) "" else start.talkgroup.toString()) }
    var module by remember { mutableStateOf(start.module) }
    var note by remember { mutableStateOf<String?>(null) }
    var secret by remember { mutableStateOf(password) }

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
        title = { Text(if (original == null) "New ${protocol.label} channel" else "Edit channel") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                Channel(protocol, id, host, port.toIntOrNull() ?: protocol.defaultPort, talkgroup.toLongOrNull() ?: 0, module)
                    .missing()?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("Delete channel", color = Failed) }
                }
            }
        },
        confirmButton = {
            val base = original ?: Channel(protocol, id)
            val edited = base.copy(
                protocol = protocol, id = id.trim(), title = title.trim(), host = host,
                port = port.toIntOrNull() ?: protocol.defaultPort, talkgroup = talkgroup.toLongOrNull() ?: 0,
                module = module.trim().uppercase(),
            )
            TextButton(enabled = edited.missing() == null, onClick = {
                onSave(edited, if (protocol.needsPassword) secret else "")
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

/** A tone gain for the label: "+1.5 dB", "-6 dB", "0 dB". */
private fun dB(v: Double): String {
    val r = kotlin.math.round(v * 10) / 10
    val t = if (r == kotlin.math.floor(r)) r.toInt().toString() else r.toString()
    return (if (r > 0) "+" else "") + t + " dB"
}
