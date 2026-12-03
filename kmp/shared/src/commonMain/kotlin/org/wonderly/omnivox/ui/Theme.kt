package org.wonderly.omnivox.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import org.wonderly.omnivox.Protocol

/** Omnivox's colours: the same on every platform, light or dark with the system. */
@Composable
fun OmnivoxTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = if (dark) {
            darkColorScheme(
                primary = Color(0xFFFFB74D),
                onPrimary = Color(0xFF3E2500),
                primaryContainer = Color(0xFF5A3A00),
                onPrimaryContainer = Color(0xFFFFDDB3),
                secondary = Color(0xFF80CBC4),
                background = Color(0xFF121416),
                surface = Color(0xFF121416),
                surfaceContainer = Color(0xFF1C1F22),
                surfaceContainerHigh = Color(0xFF24282C),
            )
        } else {
            lightColorScheme(
                primary = Color(0xFFB25E00),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFFFDDB3),
                onPrimaryContainer = Color(0xFF2A1700),
                secondary = Color(0xFF00796B),
                background = Color(0xFFF8F9FA),
                surface = Color(0xFFF8F9FA),
                surfaceContainer = Color(0xFFEFF1F3),
                surfaceContainerHigh = Color(0xFFE6E9EC),
            )
        },
        content = content,
    )
}

/** Each network's badge colour: light on a dark background, deep on a light one. */
val Protocol.color: Color
    @Composable get() {
        val dark = isSystemInDarkTheme()
        return when (this) {
            Protocol.P25 -> if (dark) Color(0xFF4FC3F7) else Color(0xFF0277BD)
            Protocol.DMR -> if (dark) Color(0xFF81C784) else Color(0xFF2E7D32)
            Protocol.YSF -> if (dark) Color(0xFFBA68C8) else Color(0xFF7B1FA2)
            Protocol.NXDN -> if (dark) Color(0xFFFF8A65) else Color(0xFFD84315)
            Protocol.DSTAR -> if (dark) Color(0xFF7986CB) else Color(0xFF303F9F)
            Protocol.ECHOLINK -> if (dark) Color(0xFFE57373) else Color(0xFFC62828)
        }
    }

val Live = Color(0xFF66BB6A)
val Talking = Color(0xFFFFB74D)
val Failed = Color(0xFFEF5350)
