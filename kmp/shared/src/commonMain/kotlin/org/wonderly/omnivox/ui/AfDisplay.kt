package org.wonderly.omnivox.ui

import androidx.compose.foundation.Canvas
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import org.wonderly.omnivox.Session
import org.wonderly.omnivox.audio.LEVEL_FLOOR_DB
import org.wonderly.omnivox.audio.LEVEL_TOP_DB
import org.wonderly.omnivox.audio.LevelSummary
import org.wonderly.omnivox.audio.METER_FALL_DB_PER_S

private const val AF_FLOOR = LEVEL_FLOOR_DB
private const val AF_TOP = LEVEL_TOP_DB

/** The graph takes the meter's reading this often, nanoseconds. */
private const val AF_SAMPLE_NS = 20_000_000L

/** Samples the graph keeps: 3 seconds at one per 20 ms. */
private const val AF_HISTORY = 150

private const val AF_FALL_DB_PER_S = METER_FALL_DB_PER_S

/**
 * The meter's colours, one every 5 dB from -45 to -20 dBFS and blended
 * between: white at and below -45, then blue, green, yellow, orange, and red
 * at and above -20.
 */
private val afStops = listOf(
    -45f to Color(0xFFF5F5F5), // white
    -40f to Color(0xFF42A5F5), // blue
    -35f to Color(0xFF66BB6A), // green
    -30f to Color(0xFFFFEE58), // yellow
    -25f to Color(0xFFFFA726), // orange
    -20f to Color(0xFFEF5350), // red
)

private val afBackground = Color(0xFF12161C)

/**
 * The received-audio display: a graph of the AF meter's reading every 20 ms,
 * newest at the right next to the meter and older readings scrolling off to
 * the left, then the vertical AF meter itself.
 */
@Composable
fun AfDisplay(session: Session, modifier: Modifier = Modifier) =
    AfDisplay(session, { session.heardLevelDBFS() }, modifier)

/**
 * The same display for any level, dBFS, read once a frame: the microphone
 * while transmitting uses it, so your own level reads on the same scale as
 * every station heard. Starts over when source changes.
 */
@Composable
fun AfDisplay(source: Any, level: () -> Float, modifier: Modifier = Modifier) {
    val history = remember(source) { FloatArray(AF_HISTORY) { AF_FLOOR } }
    var newest by remember { mutableLongStateOf(0L) } // samples taken; also redraws
    var meter by remember { mutableFloatStateOf(AF_FLOOR) }

    LaunchedEffect(source) {
        var shown = AF_FLOOR
        var lastFrame = 0L
        var nextSample = 0L
        var taken = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (lastFrame == 0L) 0f else (now - lastFrame) / 1e9f
                lastFrame = now
                // Fast attack, steady fall, like a peak meter.
                val heard = level().coerceIn(AF_FLOOR, AF_TOP)
                shown = if (heard >= shown) heard else max(heard, shown - AF_FALL_DB_PER_S * dt)
                meter = shown
                // One graph sample per 20 ms of real time, whatever the frame rate;
                // after a long pause (app in the background) start again from now.
                if (nextSample == 0L || now - nextSample > 1_000_000_000L) nextSample = now
                while (now >= nextSample) {
                    history[(taken % AF_HISTORY).toInt()] = shown
                    taken++
                    nextSample += AF_SAMPLE_NS
                }
                newest = taken
            }
        }
    }

    // The graph takes the width left after the meter, up to 240 dp, and is
    // left out below 40 dp; the pair sits at the right of whatever it's given.
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterEnd) {
    val graphWidth = (maxWidth - 18.dp).coerceAtMost(240.dp).let { if (it >= 40.dp) it else 0.dp }
    Row(Modifier.fillMaxHeight()) {
        if (graphWidth > 0.dp) {
            Canvas(Modifier.width(graphWidth).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(afBackground)) {
                val taken = newest
                val brush = afBrush(size.height)
                val bar = size.width / AF_HISTORY
                val count = minOf(taken, AF_HISTORY.toLong()).toInt()
                for (age in 0 until count) {
                    val level = history[((taken - 1 - age) % AF_HISTORY).toInt()]
                    if (level <= AF_FLOOR) continue
                    // Louder samples are taller, reach hotter colours, and are
                    // drawn more solidly, so loud stretches look denser.
                    val f = afFraction(level)
                    val top = size.height * (1 - f)
                    val x = size.width - (age + 1) * bar // newest at the right edge
                    drawRect(brush, Offset(x, top), Size(bar, size.height - top), alpha = 0.3f + 0.7f * f)
                }
            }
            Spacer(Modifier.width(4.dp))
        }
        Canvas(Modifier.width(14.dp).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(afBackground)) {
            val brush = afBrush(size.height)
            drawRect(brush, alpha = 0.15f) // the unlit scale
            val top = size.height * (1 - afFraction(meter))
            drawRect(brush, Offset(0f, top), Size(size.width, size.height - top))
        }
    }
    }
}

/** Fraction of the height from the bottom for a level. */
private fun afFraction(db: Float) = ((db - AF_FLOOR) / (AF_TOP - AF_FLOOR)).coerceIn(0f, 1f)

/** The colour scale, painted top (AF_TOP) to bottom (AF_FLOOR) over a height. */
private fun afBrush(height: Float) = Brush.verticalGradient(
    *afStops.map { (db, color) -> (1 - afFraction(db)) to color }.reversed().toTypedArray(),
    startY = 0f,
    endY = height,
)

/** The scale's colour at a level, blended between the 5 dB stops. */
fun afColor(db: Float): Color {
    if (db <= afStops.first().first) return afStops.first().second
    for (i in 1 until afStops.size) {
        val (hiDB, hi) = afStops[i]
        if (db <= hiDB) {
            val (loDB, lo) = afStops[i - 1]
            return lerp(lo, hi, (db - loDB) / (hiDB - loDB))
        }
    }
    return afStops.last().second
}

/** The colour scale left (AF_FLOOR) to right (AF_TOP) over a width. */
private fun afHBrush(width: Float) = Brush.horizontalGradient(
    *afStops.map { (db, color) -> afFraction(db) to color }.toTypedArray(),
    startX = 0f,
    endX = width,
)

/**
 * A transmission's levels, MSeven's station-level column laid on its side
 * for a vertical list: the whole AF scale left to right (-60 dBFS to 0, the
 * scale's colours dimmed, ticks every 10 dB), a faint chip from the left up
 * to the noise floor, and a solid chip from the voice's P10 to its P90 in
 * the scale's colours, with a white line at its mean. Every row draws the
 * same scale at the same width, so the chips line up down the list: further
 * right is louder, wider is more dynamic range. The mean is written to the
 * left, in its colour.
 */
@Composable
fun LevelChip(summary: LevelSummary?, modifier: Modifier = Modifier, width: Dp = 150.dp) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            summary?.let { "${it.mean.roundToInt()}" } ?: "",
            // Wide enough for "-36" at any text size, never wrapping.
            Modifier.widthIn(min = 30.dp),
            maxLines = 1, softWrap = false,
            // The scale's white end is unreadable on a light background:
            // the text color stands in for it there.
            color = summary?.let { m ->
                val c = afColor(m.mean)
                if (c.luminance() > 0.7f && MaterialTheme.colorScheme.background.luminance() > 0.5f) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else c
            } ?: Color.Unspecified,
            fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.End,
        )
        Spacer(Modifier.width(6.dp))
        Canvas(Modifier.width(width).height(20.dp).clip(RoundedCornerShape(4.dp)).background(afBackground)) {
            val brush = afHBrush(size.width)
            drawRect(brush, alpha = 0.22f)
            fun x(db: Float) = size.width * afFraction(db)
            for (db in -50..-10 step 10) {
                drawRect(Color.White.copy(alpha = 0.18f), Offset(x(db.toFloat()) - 0.5f, 0f), Size(1f, size.height))
            }
            val s = summary ?: return@Canvas
            val inset = 3.dp.toPx()
            val h = size.height - 2 * inset
            // Noise floor.
            val fx = maxOf(x(s.floor), 1.5f)
            drawRoundRect(brush, Offset(0f, inset), Size(fx, h), CornerRadius(2.dp.toPx()), alpha = 0.45f)
            // Voice range.
            var left = x(s.p10)
            var right = x(s.p90)
            val least = 4.dp.toPx()
            if (right - left < least) {
                val mid = (left + right) / 2
                left = mid - least / 2
                right = mid + least / 2
            }
            val r = CornerRadius(3.dp.toPx())
            drawRoundRect(brush, Offset(left, inset), Size(right - left, h), r)
            drawRoundRect(Color.Black.copy(alpha = 0.6f), Offset(left, inset), Size(right - left, h), r, style = Stroke(1.dp.toPx()))
            val mx = x(s.mean).coerceIn(left, right)
            drawRect(Color.White, Offset(mx - 0.75f, inset), Size(1.5f, h))
        }
    }
}
