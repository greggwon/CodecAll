package org.wonderly.omnivox.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import org.wonderly.omnivox.Settings

/** Mutes received audio (Settings.muted); red while muted. */
@Composable
fun MuteButton() {
    val muted = Settings.muted
    IconButton(onClick = { Settings.muted = !muted }) {
        if (muted) Icon(Icons.AutoMirrored.Filled.VolumeOff, "Unmute", tint = Failed)
        else Icon(Icons.AutoMirrored.Filled.VolumeUp, "Mute")
    }
}
