package com.mazmk.speedbreaker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.mazmk.speedbreaker.AppViewModel
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.Sample
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.core.SpeedUnit

@Composable
fun TrafficLegend() {
    val colors = LocalTrafficColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        for ((color, label) in listOf(colors.down to R.string.download, colors.up to R.string.upload)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Dot(color)
                Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private class ChartInk(
    val text: TextMeasurer,
    val style: TextStyle,
    val grid: Color,
    val dots: Color,
)

@Composable
private fun chartInk() = ChartInk(
    rememberTextMeasurer(),
    MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
    MaterialTheme.colorScheme.outlineVariant,
    MaterialTheme.colorScheme.outline,
)

/** Dotted lines at the top and the middle and a solid baseline, with the value above the first two. */
private fun DrawScope.grid(ink: ChartInk, plot: Rect, top: String, middle: String) {
    val dots = PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 5.dp.toPx()))
    for ((fraction, label) in listOf(0f to top, 0.5f to middle, 1f to null)) {
        val y = plot.top + plot.height * fraction
        val effect = dots.takeIf { label != null }  // the baseline is solid
        drawLine(
            ink.dots.takeIf { label != null } ?: ink.grid,
            Offset(plot.left, y), Offset(plot.right, y), 1.dp.toPx(), pathEffect = effect,
        )
        if (label != null) {
            val text = ink.text.measure(label, ink.style)
            drawText(text, topLeft = Offset(plot.left, y - text.size.height))
        }
    }
}

private fun DrawScope.plotArea(ink: ChartInk): Rect {
    val line = ink.text.measure("0", ink.style).size.height
    return Rect(0f, line.toFloat(), size.width, size.height - line - 4.dp.toPx())
}

/** Room for the dot at the newest speed. */
private val END_DOT = 7.dp

/** Speeds over the last minute. Dashed lines are the limits. */
@Composable
fun SpeedGraph(
    samples: List<Sample>,
    limitDown: Long?,
    limitUp: Long?,
    unit: SpeedUnit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalTrafficColors.current
    val ink = chartInk()
    val secondsAgo = stringResource(R.string.a_minute_ago)
    val now = stringResource(R.string.now)
    val downLabel = stringResource(R.string.download_limit)
    val upLabel = stringResource(R.string.upload_limit)
    val description = stringResource(R.string.speed_graph)
    Canvas(
        modifier.fillMaxWidth().height(160.dp).semantics { contentDescription = description },
    ) {
        val plot = plotArea(ink)
        val peak = samples.maxOfOrNull { maxOf(it.down, it.up) } ?: 0
        val scale = speedScale(peak, listOfNotNull(limitDown, limitUp), unit)
        fun y(speed: Long) = plot.bottom - plot.height * speed / scale
        grid(ink, plot, Speed.format(scale, unit), Speed.format(scale / 2, unit))

        val limits = if (limitDown == limitUp) {
            listOf(Triple(limitDown, "$downLabel, $upLabel", ink.style.color))
        } else {
            listOf(Triple(limitDown, downLabel, colors.down), Triple(limitUp, upLabel, colors.up))
        }
        for ((limit, label, color) in limits) {
            if (limit == null || limit > scale) continue
            drawLine(
                color, Offset(plot.left, y(limit)), Offset(plot.right, y(limit)),
                1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
            )
            val text = ink.text.measure(label, ink.style)
            // On the right, away from the values of the grid.
            drawText(text, topLeft = Offset(plot.right - text.size.width, y(limit) - text.size.height))
        }

        val footer = plot.bottom + 4.dp.toPx()
        drawText(ink.text.measure(secondsAgo, ink.style), topLeft = Offset(0f, footer))
        val nowText = ink.text.measure(now, ink.style)
        drawText(nowText, topLeft = Offset(size.width - nowText.size.width, footer))

        val end = samples.lastOrNull()?.atMillis ?: return@Canvas
        fun x(sample: Sample) =
            plot.right - END_DOT.toPx() - (plot.width - END_DOT.toPx()) * (end - sample.atMillis) / AppViewModel.HISTORY_MILLIS
        fun series(color: Color, speed: (Sample) -> Long) {
            val line = Path()
            var last = Offset.Zero
            samples.forEachIndexed { index, sample ->
                val at = Offset(x(sample), y(speed(sample)))
                if (index == 0) {
                    line.moveTo(at.x, at.y)
                } else {
                    // Rounds the corners without ever going above or below a sample.
                    val middle = (last.x + at.x) / 2
                    line.cubicTo(middle, last.y, middle, at.y, at.x, at.y)
                }
                last = at
            }
            val area = Path().apply {
                addPath(line)
                lineTo(last.x, plot.bottom)
                lineTo(x(samples.first()), plot.bottom)
                close()
            }
            val fade = listOf(color.copy(alpha = 0.32f), color.copy(alpha = 0f))
            drawPath(area, Brush.verticalGradient(fade, line.getBounds().top, plot.bottom))
            drawPath(
                line, color,
                style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawCircle(color.copy(alpha = 0.25f), 7.dp.toPx(), last)
            drawCircle(color, 3.5.dp.toPx(), last)
        }
        series(colors.down) { it.down }
        series(colors.up) { it.up }
    }
}

/** Stacked columns of downloaded and uploaded data. A tap selects a column. */
@Composable
internal fun UsageChart(
    columns: List<Column>,
    selected: Int?,
    startLabel: String,
    endLabel: String,
    onSelect: (Int?) -> Unit,
) {
    val colors = LocalTrafficColors.current
    val ink = chartInk()
    val highlight = MaterialTheme.colorScheme.surfaceContainerHighest
    val description = stringResource(R.string.usage_chart)
    val scale = niceCeiling(maxOf(columns.maxOf { it.down + it.up }, 1_000_000))
    val top = Speed.formatBytes(scale)
    val middle = Speed.formatBytes(scale / 2)
    // The columns start to the right of the values, so that they don't cover them.
    val gutter = with(LocalDensity.current) {
        maxOf(ink.text.measure(top, ink.style).size.width, ink.text.measure(middle, ink.style).size.width) +
            8.dp.toPx()
    }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(180.dp)
            .semantics { contentDescription = description }
            .pointerInput(columns, selected, gutter) {
                detectTapGestures { at ->
                    val index = ((at.x - gutter) / (size.width - gutter) * columns.size).toInt()
                        .coerceIn(columns.indices)
                    onSelect(index.takeUnless { it == selected })
                }
            },
    ) {
        val plot = plotArea(ink)
        val slot = (plot.width - gutter) / columns.size
        val width = minOf(slot - 2.dp.toPx(), 24.dp.toPx())
        if (selected != null) {
            drawRoundRect(
                highlight, Offset(gutter + slot * selected, plot.top), Size(slot, plot.height),
                CornerRadius(minOf(8.dp.toPx(), slot / 2)),
            )
        }
        grid(ink, plot, top, middle)
        columns.forEachIndexed { index, column ->
            val left = gutter + slot * index + (slot - width) / 2
            val downHeight = plot.height * column.down / scale
            val upHeight = plot.height * column.up / scale
            val gap = if (column.down > 0 && column.up > 0) 2.dp.toPx() else 0f
            fun bar(color: Color, bottom: Float, height: Float, rounded: Boolean) {
                if (height <= 0) return
                val corner = CornerRadius(if (rounded) minOf(6.dp.toPx(), width / 2, height) else 0f)
                val bar = Rect(left, bottom - height, left + width, bottom)
                drawPath(
                    Path().apply { addRoundRect(RoundRect(bar, corner, corner)) }, color,
                    alpha = if (selected == null || selected == index) 1f else 0.35f,
                )
            }
            // Only the outer end of a column is rounded.
            bar(colors.down, plot.bottom, downHeight, rounded = upHeight <= gap)
            bar(colors.up, plot.bottom - downHeight - gap, upHeight - gap, rounded = true)
        }
        val footer = plot.bottom + 4.dp.toPx()
        drawText(ink.text.measure(startLabel, ink.style), topLeft = Offset(gutter, footer))
        val end = ink.text.measure(endLabel, ink.style)
        drawText(end, topLeft = Offset(size.width - end.size.width, footer))
    }
}
