package org.wonderly.omnivox.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import org.wonderly.omnivox.Session
import org.wonderly.omnivox.Talker
import org.wonderly.omnivox.qrz.Adif
import org.wonderly.omnivox.qrz.ImageCache
import org.wonderly.omnivox.qrz.Qrz

/** A photo from [ImageCache]; a plain tile until it has loaded. */
@Composable
fun CachedImage(url: String, modifier: Modifier, scale: ContentScale = ContentScale.Crop) {
    LaunchedEffect(url) { ImageCache.load(url) }
    val bmp = ImageCache.images[url]
    if (bmp != null) Image(bmp, null, modifier, contentScale = scale)
    else Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh))
}

/** A heard station: radio ID and QRZ.com details, QRZ page photos, and logging the contact. */
@Composable
fun StationCard(t: Talker, session: Session, onDismiss: () -> Unit) {
    val call = t.callsign
    var photos by remember(call) { mutableStateOf<List<String>?>(null) }
    var big by remember { mutableStateOf<String?>(null) }
    var comment by remember { mutableStateOf("") }
    var logging by remember { mutableStateOf(false) }
    var logged by remember { mutableStateOf(false) }
    var logError by remember { mutableStateOf<String?>(null) }
    val uri = LocalUriHandler.current

    LaunchedEffect(call, Qrz.loginCall) {
        if (call != null && Qrz.loginCall != null) {
            t.lookUpQrz()
            Qrz.pagePhotos(call) { photos = it }
        }
    }

    big?.let { url ->
        Dialog(onDismissRequest = { big = null }) {
            CachedImage(url, Modifier.fillMaxWidth().heightIn(max = 640.dp).clip(RoundedCornerShape(12.dp)).clickable { big = null }, ContentScale.Fit)
        }
    }

    val u = t.user
    val q = t.qrz
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(call ?: t.who, fontSize = 28.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val name = q?.name?.ifEmpty { null } ?: u?.name ?: ""
                val place = q?.qth?.ifEmpty { null } ?: u?.place ?: ""
                if (name.isNotEmpty()) Text(name, style = MaterialTheme.typography.titleMedium)
                if (place.isNotEmpty()) Text(place, style = MaterialTheme.typography.bodyMedium)
                if (q != null && q.grid.isNotEmpty()) Text("Grid ${q.grid}", style = MaterialTheme.typography.bodyMedium)
                Text("Heard ${t.at} on ${session.channel.protocol.label} ${session.channel.name} · ${t.who}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                when {
                    call == null -> {}
                    Qrz.loginCall == null -> Text("Sign in to QRZ.com in Settings to see this station's QRZ details and photos.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    photos == null -> Text("Looking at the QRZ page…", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    photos!!.isEmpty() -> Text("No photos on the QRZ page.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(photos!!.filterNot { ImageCache.failed(it) }) { url ->
                            CachedImage(url, Modifier.size(120.dp).clip(RoundedCornerShape(10.dp)).clickable { big = url })
                        }
                    }
                }
                if (call != null) {
                    TextButton(onClick = { uri.openUri("https://www.qrz.com/db/$call") }) { Text("Open QRZ.com page") }

                    HorizontalDivider()
                    Text("Log this contact", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    OutlinedTextField(comment, { comment = it }, Modifier.fillMaxWidth(), label = { Text("Comment") }, minLines = 2)
                    Button(
                        enabled = Qrz.logbookCall != null && !logging && !logged,
                        onClick = {
                            logging = true
                            logError = null
                            val adif = Adif.contact(call, session.station.callsign, session.channel.protocol,
                                session.channel.name, comment, q)
                            Qrz.logContact(adif) { err ->
                                logging = false
                                logError = err
                                logged = err == null
                            }
                        },
                    ) { Text(when { logged -> "Logged to QRZ"; logging -> "Logging…"; else -> "Log to QRZ logbook" }) }
                    when {
                        Qrz.logbookCall == null -> Text("Add your QRZ Logbook API key in Settings to log contacts.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        logError != null -> Text(logError!!, style = MaterialTheme.typography.bodySmall, color = Failed)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
