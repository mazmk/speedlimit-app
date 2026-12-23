package com.mazmk.speedbreaker.ui

import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onBack) {
                            Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                        }
                    }
                },
                actions = { actions() },
            )
        },
        snackbarHost = snackbar,
    ) { insets ->
        Box(Modifier.padding(insets).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 720.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

@Composable
fun Section(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
            if (title != null) SectionTitle(title)
            content()
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) = Text(
    text,
    modifier.semantics { heading() },
    style = MaterialTheme.typography.titleMedium,
)

/** Something the user should know, with an optional button to deal with it. */
@Composable
fun Notice(text: String, important: Boolean, action: @Composable () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val container = if (important) colors.errorContainer else colors.secondaryContainer
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(container)) {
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

private const val LARGE_TEXT = 1.25f

@Composable
fun <T> Choice(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) {
    if (LocalDensity.current.fontScale > LARGE_TEXT) {  // the labels don't fit side by side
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
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = selected == value,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis) }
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

/** The icon of an installed app, or [fallback] if there is none. */
@Composable
fun AppIcon(packageName: String, size: Dp = 40.dp, @DrawableRes fallback: Int = R.drawable.ic_apps) {
    val context = LocalContext.current
    val icon by produceState(icons.get(packageName), packageName) {
        value = icons.get(packageName) ?: withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager.getApplicationIcon(packageName).toBitmap(112, 112)
                    .asImageBitmap()
            }.getOrNull()?.also { icons.put(packageName, it) }
        }
    }
    val image = icon
    if (image != null) {
        Image(image, contentDescription = null, Modifier.size(size))
    } else {
        Icon(
            painterResource(fallback),
            contentDescription = null,
            Modifier.size(size).padding(size / 6),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
