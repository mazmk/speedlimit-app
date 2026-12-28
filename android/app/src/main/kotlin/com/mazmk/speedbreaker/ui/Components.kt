package com.mazmk.speedbreaker.ui

import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.core.SpeedUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A titled, scrolling screen whose content stays readable on tablets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Screen(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
    snackbar: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onBack) {
                            Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                        }
                    }
                },
                actions = { actions() },
                colors = TopAppBarDefaults.topAppBarColors(
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        snackbarHost = snackbar,
    ) { insets ->
        Box(Modifier.padding(insets).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 720.dp),
                contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

@Composable
fun Section(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Panel {
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(16.dp)) {
            if (title != null) SectionTitle(title)
            content()
        }
    }
}

/** The card that everything on a screen sits on. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable () -> Unit,
) = Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.large, color, content = content)

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) = Text(
    text,
    modifier.semantics { heading() },
    style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
)

/** Something the user should know, with an optional button to deal with it. */
@Composable
fun Notice(text: String, important: Boolean, action: @Composable () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Panel(color = if (important) colors.errorContainer else colors.tertiaryContainer) {
        Row(
            Modifier.padding(16.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            val icon = if (important) R.drawable.ic_warning else R.drawable.ic_info
            Icon(painterResource(icon), contentDescription = null)
            Column {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                action()
            }
        }
    }
}

@Composable
fun Secondary(text: String, modifier: Modifier = Modifier) = Text(
    text,
    modifier,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodyMedium,
)

@Composable
fun Dot(color: Color, size: Dp = 10.dp) = Box(Modifier.size(size).background(color, CircleShape))

/** An icon on a rounded tile. */
@Composable
fun Badge(
    @DrawableRes icon: Int,
    size: Dp = 40.dp,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Box(
        Modifier.size(size).background(container, RoundedCornerShape(size * 0.32f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = null, Modifier.size(size * 0.55f), tint)
    }
}

/** A short state, such as "Blocked", on a coloured background. */
@Composable
fun Pill(
    text: String,
    @DrawableRes icon: Int? = null,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    color: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.background(container, RoundedCornerShape(10.dp)).padding(8.dp, 4.dp),
        Arrangement.spacedBy(5.dp),
        Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, Modifier.size(15.dp), color)
        Text(text, color = color, style = MaterialTheme.typography.labelMedium)
    }
}

/** Two things next to each other and equally high, or below each other if the text is large. */
@Composable
fun SideBySide(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    if (hasLargeText()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            first(Modifier.fillMaxWidth())
            second(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(12.dp)) {
            first(Modifier.weight(1f).fillMaxHeight())
            second(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/** An amount that matters, with a coloured arrow for its direction. */
@Composable
fun Amount(label: String, value: String, isDown: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        DirectionBadge(isDown)
        Column(Modifier.weight(1f)) {
            Text(
                label,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
            FittingNumber(value, 24.sp)
        }
    }
}

/** Shrinks to the width it gets. The height stays the same, so that neighbours can align to it. */
@Composable
fun FittingNumber(text: String, size: TextUnit) = Text(
    text,
    Modifier.height(with(LocalDensity.current) { (size * 1.25f).toDp() }).wrapContentHeight(),
    maxLines = 1,
    style = NumberStyle,
    autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = size),
)

@Composable
fun DirectionBadge(isDown: Boolean, size: Dp = 40.dp) {
    val traffic = LocalTrafficColors.current
    val color = if (isDown) traffic.down else traffic.up
    Badge(if (isDown) R.drawable.ic_down else R.drawable.ic_up, size, color.copy(alpha = 0.14f), color)
}

private const val LARGE_TEXT = 1.25f

/** Labels that normally fit side by side don't any more. */
@Composable
fun hasLargeText() = LocalDensity.current.fontScale > LARGE_TEXT

@Composable
fun <T> Choice(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) {
    if (hasLargeText()) {
        Column(Modifier.selectableGroup()) {
            for ((value, label) in options) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected == value, role = Role.RadioButton) { onSelect(value) }
                        .heightIn(min = 48.dp),
                    Arrangement.spacedBy(12.dp),
                    Alignment.CenterVertically,
                ) {
                    RadioButton(selected == value, onClick = null)
                    Text(stringResource(label))
                }
            }
        }
        return
    }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainerHigh, shape)
            .padding(4.dp)
            .selectableGroup(),
        Arrangement.spacedBy(4.dp),
    ) {
        for ((value, label) in options) {
            val isSelected = selected == value
            val container by animateColorAsState(if (isSelected) colors.primary else Color.Transparent)
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(container)
                    .selectable(isSelected, role = Role.RadioButton) { onSelect(value) }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(label),
                    color = if (isSelected) colors.onPrimary else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun limitText(limit: Long?, unit: SpeedUnit): String =
    limit?.let { Speed.format(it, unit) } ?: stringResource(R.string.unlimited)

fun downText(amount: String) = unbroken("↓ $amount")
fun upText(amount: String) = unbroken("↑ $amount")

/** Keeps "1 MB/s" on one line, by a no-break space and word joiners around the slash. */
private fun unbroken(text: String) = text.replace(' ', '\u00A0').replace("/", "\u2060/\u2060")

fun speedsText(down: Long, up: Long, unit: SpeedUnit) =
    downText(Speed.format(down, unit)) + "   " + upText(Speed.format(up, unit))

fun bytesText(down: Long, up: Long) =
    downText(Speed.formatBytes(down)) + "   " + upText(Speed.formatBytes(up))

private val icons = LruCache<String, ImageBitmap>(200)

/** The icon of an installed app, or the first letter of its [label], or [fallback]. */
@Composable
fun AppIcon(
    packageName: String,
    size: Dp = 40.dp,
    label: String? = null,
    @DrawableRes fallback: Int = R.drawable.ic_apps,
) {
    val context = LocalContext.current
    val icon by produceState(icons.get(packageName), packageName) {
        value = icons.get(packageName) ?: withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager.getApplicationIcon(packageName).toBitmap(144, 144)
                    .asImageBitmap()
            }.getOrNull()?.also { icons.put(packageName, it) }
        }
    }
    val image = icon
    val letter = label?.firstOrNull { it.isLetterOrDigit() }
    when {
        image != null -> Image(image, contentDescription = null, Modifier.size(size))
        letter != null -> Box(
            Modifier
                .size(size)
                .background(
                    MONOGRAM_COLORS[packageName.hashCode().mod(MONOGRAM_COLORS.size)],
                    RoundedCornerShape(size * 0.32f),
                )
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            // Follows the size of the tile, not the text size of the phone.
            val textSize = with(LocalDensity.current) { (size * 0.5f).toSp() }
            Text(
                letter.uppercase(),
                color = Color.White,
                style = NumberStyle.copy(fontSize = textSize, lineHeight = textSize),
            )
        }
        else -> Badge(fallback, size)
    }
}

private val MONOGRAM_COLORS =
    listOf(0xFF1F7A6D, 0xFF6A4FB3, 0xFFA83F6F, 0xFF3D6B2E, 0xFF2F5C8F, 0xFF8A5A1F).map { Color(it) }
