package com.mazmk.speedbreaker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.core.Limits
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.core.SpeedUnit

/** The limits for download and upload. A tap opens a sheet, and the choice applies right away. */
@Composable
fun LimitTiles(
    down: Long?,
    up: Long?,
    unit: SpeedUnit,
    onDown: (Long?) -> Unit,
    onUp: (Long?) -> Unit,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    downNote: String? = null,
    upNote: String? = null,
) = SideBySide(
    { LimitTile(true, down, unit, downNote, color, it, onDown) },
    { LimitTile(false, up, unit, upNote, color, it, onUp) },
)

@Composable
private fun LimitTile(
    isDown: Boolean,
    limit: Long?,
    unit: SpeedUnit,
    note: String?,
    color: Color,
    modifier: Modifier,
    onLimit: (Long?) -> Unit,
) {
    val title = stringResource(if (isDown) R.string.download_limit else R.string.upload_limit)
    var editing by rememberSaveable { mutableStateOf(false) }
    Surface(modifier, MaterialTheme.shapes.medium, color) {
        Column(
            Modifier.clickable(role = Role.Button) { editing = true }.padding(16.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DirectionBadge(isDown)
                Spacer(Modifier.weight(1f))
                Icon(
                    painterResource(R.drawable.ic_chevron),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column {
                Text(
                    title,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
                FittingNumber(limitText(limit, unit), 28.sp)
            }
            if (note != null) Secondary(note)
        }
    }
    if (editing) {
        LimitSheet(title, isDown, limit, unit, onDismiss = { editing = false }) {
            onLimit(it)
            editing = false
        }
    }
}

private const val COLUMNS = 4

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LimitSheet(
    title: String,
    isDown: Boolean,
    limit: Long?,
    unit: SpeedUnit,
    onDismiss: () -> Unit,
    onLimit: (Long?) -> Unit,
) {
    val state = rememberBottomSheetState(
        SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(onDismiss, sheetState = state) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
            Arrangement.spacedBy(20.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DirectionBadge(isDown)
                Text(title, style = MaterialTheme.typography.headlineSmall)
            }
            val columns = if (hasLargeText()) COLUMNS / 2 else COLUMNS
            Column(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
                for (row in (Speed.PRESETS + null).chunked(columns)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (preset in row) {
                            Preset(limitText(preset, unit), limit == preset, Modifier.weight(1f)) {
                                onLimit(preset)
                            }
                        }
                    }
                }
            }
            CustomLimit(limit, unit, onLimit)
        }
    }
}

@Composable
private fun Preset(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) colors.secondaryContainer else colors.surfaceContainerHigh)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (selected) colors.onSecondaryContainer else colors.onSurface,
            maxLines = 1,
            style = NumberStyle,
            autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 18.sp),
        )
    }
}

@Composable
private fun CustomLimit(limit: Long?, unit: SpeedUnit, onLimit: (Long?) -> Unit) {
    var text by rememberSaveable(unit) {
        mutableStateOf(limit?.takeUnless { it in Speed.PRESETS }?.let { Speed.kiloText(it, unit) }.orEmpty())
    }
    val parsed = Speed.parseKilo(text, unit)
    val wrong = text.isNotBlank() && parsed == null
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = {
            val bits = unit == SpeedUnit.BITS
            Text(stringResource(if (bits) R.string.custom_kbit else R.string.custom_kb))
        },
        isError = wrong,
        supportingText = {
            when {
                wrong -> Text(
                    stringResource(
                        R.string.custom_error,
                        Speed.format(Limits.MIN, unit), Speed.format(Limits.MAX, unit),
                    ),
                )
                parsed != null -> Text("= " + Speed.format(parsed, unit))
            }
        },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { if (parsed != null) onLimit(parsed) }),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        { onLimit(parsed) },
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        enabled = parsed != null,
        shape = MaterialTheme.shapes.medium,
    ) {
        Text(stringResource(R.string.set_limit), style = MaterialTheme.typography.titleMedium)
    }
}
