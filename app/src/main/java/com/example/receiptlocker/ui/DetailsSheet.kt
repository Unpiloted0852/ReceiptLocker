package com.example.receiptlocker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.receiptlocker.data.CATEGORIES
import com.example.receiptlocker.data.Doc
import com.example.receiptlocker.data.DocType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Edit a document's details. [doc] seeds the form; [onSave] gets the edited copy. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailsSheet(
    doc: Doc,
    heading: String,
    saveLabel: String,
    onDismiss: () -> Unit,
    onSave: (Doc) -> Unit,
) {
    var type by remember { mutableStateOf(doc.type) }
    var title by remember { mutableStateOf(doc.title) }
    var date by remember { mutableStateOf(doc.date) }
    var amount by remember { mutableStateOf(doc.amount?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "") }
    var currency by remember { mutableStateOf(doc.currency ?: "") }
    var category by remember { mutableStateOf(doc.category) }
    var notes by remember { mutableStateOf(doc.notes) }
    var pickDate by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().imePadding(),
        ) {
            Text(heading, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(16.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                DocType.entries.forEachIndexed { i, t ->
                    SegmentedButton(
                        selected = type == t, onClick = { type = t },
                        shape = SegmentedButtonDefaults.itemShape(i, DocType.entries.size),
                    ) { Text(t.label) }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                title, { title = it },
                label = { Text(if (type == DocType.RECEIPT) "Store" else "Title") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                prettyDate(date), {},
                readOnly = true,
                label = { Text("Date") },
                trailingIcon = { IconButton({ pickDate = true }) { Icon(Icons.Outlined.CalendarMonth, "Pick date") } },
                modifier = Modifier.fillMaxWidth(),
            )
            if (type == DocType.RECEIPT) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        amount, { amount = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                        label = { Text("Total") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        currency, { currency = it.take(3) },
                        label = { Text("Cur.") },
                        singleLine = true,
                        modifier = Modifier.width(84.dp),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("€", "$", "£").forEach { c ->
                        FilterChip(selected = currency == c, onClick = { currency = c }, label = { Text(c) })
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("Category", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CATEGORIES.forEach { c ->
                    FilterChip(selected = category == c, onClick = { category = if (category == c) null else c }, label = { Text(c) })
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = {
                    onSave(
                        doc.copy(
                            type = type,
                            title = title.trim().ifEmpty { if (type == DocType.RECEIPT) "Receipt" else "Document" },
                            date = date,
                            amount = if (type == DocType.RECEIPT) amount.replace(',', '.').toDoubleOrNull() else null,
                            currency = currency.trim().ifEmpty { null },
                            category = category,
                            notes = notes.trim(),
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(saveLabel) }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (pickDate) {
        val initial = runCatching { LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
        val state = rememberDatePickerState(initialSelectedDateMillis = initial)
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton({
                    state.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton({ pickDate = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}
