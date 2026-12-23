package com.mazmk.speedbreaker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mazmk.speedbreaker.R
import com.mazmk.speedbreaker.core.Limits
import com.mazmk.speedbreaker.core.Speed
import com.mazmk.speedbreaker.core.SpeedUnit

/** Shows a limit. A tap opens a sheet to change it, and the choice applies right away. */
@Composable
fun LimitRow(title: String, limit: Long?, unit: SpeedUnit, note: String? = null, onLimit: (Long?) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { editing = true }
            .heightIn(min = 48.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (note != null) Secondary(note)
        }
        Text(limitText(limit, unit), style = MaterialTheme.typography.titleMedium)
        Icon(painterResource(R.drawable.ic_chevron), contentDescription = null)
    }
    if (editing) {
        LimitSheet(title, limit, unit, onDismiss = { editing = false }) {
            onLimit(it)
            editing = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LimitSheet(
    title: String,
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
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp, 0.dp, 24.dp, 24.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (preset in Speed.PRESETS + null) {
                    FilterChip(limit == preset, { onLimit(preset) }, { Text(limitText(preset, unit)) })
                }
            }
            CustomLimit(limit, unit, onLimit)
        }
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
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { if (parsed != null) onLimit(parsed) }),
        modifier = Modifier.fillMaxWidth(),
    )
    Button({ onLimit(parsed) }, Modifier.fillMaxWidth(), enabled = parsed != null) {
        Text(stringResource(R.string.set_limit))
    }
}
