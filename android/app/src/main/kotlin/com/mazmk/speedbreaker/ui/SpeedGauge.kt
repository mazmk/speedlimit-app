package com.mazmk.speedbreaker.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mazmk.speedbreaker.Live
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.core.SpeedUnit
import kotlin.math.cos
import kotlin.math.sin

private const val START = 150f
private const val SWEEP = 240f
private const val TICKS = 40

/**
 * How full the gauge is, from 0 to 1. It is full at the limit. Without one, the scale follows the
 * highest speed of the last minute.
 */
internal fun gaugeLevel(speed: Long, limit: Long?, peak: Long, unit: SpeedUnit): Float {
    val full = limit ?: speedScale(peak, emptyList(), unit)
    return (speed.toFloat() / full).coerceIn(0f, 1f)
}

/** Current speeds as a speedometer: download on the outer arc and upload on the inner one. */
@Composable
fun SpeedGauge(
    live: Live,
    limitDown: Long?,
    limitUp: Long?,
    unit: SpeedUnit,
    modifier: Modifier = Modifier,
) {
    val now = live.latest
    val peakDown = live.samples.maxOfOrNull { it.down } ?: 0
    val peakUp = live.samples.maxOfOrNull { it.up } ?: 0
    val motion = spring<Float>(stiffness = Spring.StiffnessLow)
    val down by animateFloatAsState(gaugeLevel(now?.down ?: 0, limitDown, peakDown, unit), motion)
    val up by animateFloatAsState(gaugeLevel(now?.up ?: 0, limitUp, peakUp, unit), motion)

    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val diameter: Dp = minOf(maxWidth, 288.dp)
        // The arcs leave the bottom of the circle open, so the box ends a little below them.
        Box(Modifier.width(diameter).aspectRatio(1 / 0.9f), Alignment.TopCenter) {
            Canvas(Modifier.size(diameter)) {
                ticks(down)
                arc(8.dp.toPx() + TICK.toPx(), 16.dp.toPx(), down, Road.Traffic.down)
                arc(32.dp.toPx() + TICK.toPx(), 8.dp.toPx(), up, Road.Traffic.up)
            }
            Column(
                Modifier.padding(top = diameter * 0.27f).width(diameter * 0.54f)
                    .semantics(mergeDescendants = true) {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Direction(R.string.download, R.drawable.ic_down, Road.Traffic.down)
                val text = now?.let { Speed.format(it.down, unit) } ?: "–"
                Text(
                    text.substringBeforeLast(' '),
                    Modifier.height(diameter * 0.24f),
                    maxLines = 1,
                    style = NumberStyle,
                    autoSize = TextAutoSize.StepBased(minFontSize = 20.sp, maxFontSize = 68.sp),
                )
                Text(
                    text.substringAfterLast(' ', ""),
                    color = Road.OnAsphaltMuted,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (!hasLargeText()) {
                Upload(now?.up, unit, Modifier.align(Alignment.BottomCenter).width(diameter * 0.62f))
            }
        }
        // Large text doesn't fit into the opening of the arcs, so it goes below them.
        if (hasLargeText()) Upload(now?.up, unit, Modifier.padding(top = diameter * 0.82f))
    }
}

@Composable
private fun Upload(speed: Long?, unit: SpeedUnit, modifier: Modifier) {
    Column(
        modifier.semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Direction(R.string.upload, R.drawable.ic_up, Road.Traffic.up)
        FittingNumber(speed?.let { Speed.format(it, unit) } ?: "–", 26.sp)
    }
}

@Composable
private fun Direction(label: Int, icon: Int, color: Color) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), contentDescription = null, Modifier.size(16.dp), color)
        Text(
            stringResource(label),
            color = Road.OnAsphaltMuted,
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

private val TICK = 10.dp

/** Marks around the outside, lit up to the level of the outer arc. */
private fun DrawScope.ticks(level: Float) {
    val radius = size.minDimension / 2
    for (index in 0..TICKS) {
        val fraction = index / TICKS.toFloat()
        val angle = Math.toRadians((START + SWEEP * fraction).toDouble())
        val direction = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        val length = (if (index % 10 == 0) TICK else TICK / 2).toPx()
        val lit = level > 0 && fraction <= level
        drawLine(
            if (lit) Road.Paint else Road.Groove,
            center + direction * (radius - 1.dp.toPx()),
            center + direction * (radius - length),
            2.dp.toPx(),
            StrokeCap.Round,
        )
    }
}

private fun DrawScope.arc(inset: Float, width: Float, level: Float, color: Color) {
    val edge = inset + width / 2
    val area = Size(size.width - edge * 2, size.height - edge * 2)
    val stroke = Stroke(width, cap = StrokeCap.Round)
    drawArc(Road.Groove, START, SWEEP, false, Offset(edge, edge), area, style = stroke)
    if (level > 0) {
        drawArc(color, START, SWEEP * level, false, Offset(edge, edge), area, style = stroke)
    }
}

/** The stripes of a speed breaker. They are painted only while the limiter is running. */
@Composable
fun RoadStripes(active: Boolean, modifier: Modifier = Modifier) {
    val paint by animateColorAsState(if (active) Road.Paint else Road.Groove)
    Canvas(modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(4.dp))) {
        val slant = size.height
        // A whole number of stripes, so that both ends look the same.
        val count = (size.width / 28.dp.toPx()).toInt().coerceAtLeast(1)
        val step = size.width / count
        for (index in -1..count) {
            val left = index * step
            val stripe = Path().apply {
                moveTo(left + slant, 0f)
                lineTo(left + slant + step / 2, 0f)
                lineTo(left + step / 2, size.height)
                lineTo(left, size.height)
                close()
            }
            drawPath(stripe, paint)
        }
    }
}
