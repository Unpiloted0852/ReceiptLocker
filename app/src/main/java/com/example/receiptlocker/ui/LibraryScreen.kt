package com.example.receiptlocker.ui

import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import com.example.receiptlocker.BuildConfig
import com.example.receiptlocker.data.Library
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.receiptlocker.AppModel
import com.example.receiptlocker.Screen
import com.example.receiptlocker.data.Doc
import com.example.receiptlocker.data.DocType
import com.example.receiptlocker.data.formatMoney
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private enum class Filter(val label: String) { ALL("All"), RECEIPTS("Receipts"), DOCUMENTS("Documents") }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(model: AppModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val docs by model.library.docs.collectAsState()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(Filter.ALL) }
    var category by remember { mutableStateOf<String?>(null) }
    val selected = remember { mutableStateOf(setOf<String>()) }
    var showNew by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    // ---- launchers
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { uris ->
        model.addPages(uris)
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importPdf(uri)
    }

    // ---- filtering
    val q = plain(query.trim())
    val shown = docs.filter { d ->
        (filter == Filter.ALL || (filter == Filter.RECEIPTS) == (d.type == DocType.RECEIPT)) &&
            (category == null || d.category == category) &&
            (q.isEmpty() || listOfNotNull(d.title, d.category, d.notes, d.amountLabel, d.date, d.text).any { plain(it).contains(q) })
    }
    val categories = docs.mapNotNull { it.category }.distinct().sorted()
    val selecting = selected.value.isNotEmpty()

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LazyColumn(
            contentPadding = PaddingValues(bottom = 120.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Receipt Locker", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        Text(
                            "${docs.size} ${if (docs.size == 1) "document" else "documents"}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        AppMenu(model)
                    }
                    Spacer(Modifier.height(10.dp))
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Search titles, stores, text…") },
                        leadingIcon = { Icon(Icons.Outlined.Search, null) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Outlined.Close, "Clear") } },
                        singleLine = true,
                        shape = CircleShape,
                        colors = TextFieldDefaults.colors(
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(Filter.entries) { f ->
                        FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.label) })
                    }
                    items(categories) { c ->
                        FilterChip(selected = category == c, onClick = { category = if (category == c) null else c }, label = { Text(c) })
                    }
                }
            }

            if (docs.isEmpty()) item { EmptyState() }
            else if (shown.isEmpty()) item {
                Text("Nothing matches.", Modifier.padding(32.dp).fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            val groups = shown.groupBy { monthOf(it.date) }
            groups.forEach { (month, list) ->
                item(key = "h$month") { MonthHeader(month) }
                items(list, key = { it.id }) { d ->
                    DocRow(
                        model, d,
                        selected = d.id in selected.value,
                        modifier = Modifier.animateItem().combinedClickable(
                            onClick = {
                                if (selecting) selected.value = selected.value.toggle(d.id)
                                else model.go(Screen.Document(d.id))
                            },
                            onLongClick = { selected.value = selected.value.toggle(d.id) },
                        ),
                    )
                }
            }
        }

        // ---- selection bar
        AnimatedVisibility(selecting, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shadowElevation = 6.dp) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ selected.value = emptySet() }) { Icon(Icons.Outlined.Close, "Cancel") }
                    Text("${selected.value.size} selected", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton({ selected.value = shown.map { it.id }.toSet() }) { Icon(Icons.Outlined.SelectAll, "Select all") }
                    IconButton({
                        val files = selected.value.mapNotNull { model.library.get(it) }.map { model.shareFile(it) }
                        val uris = ArrayList(files.map { FileProvider.getUriForFile(context, "${context.packageName}.provider", it) })
                        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                            type = "application/pdf"; putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(send, "Share"))
                    }) { Icon(Icons.Outlined.Share, "Share") }
                    IconButton({ confirmDelete = true }) { Icon(Icons.Outlined.Delete, "Delete") }
                }
            }
        }

        // ---- scan buttons
        if (!selecting) Column(
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(20.dp),
            horizontalAlignment = Alignment.End,
        ) {
            SmallFloatingActionButton(
                onClick = { showNew = true },
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
            ) { Icon(Icons.Rounded.Add, "More ways to add") }
            Spacer(Modifier.height(12.dp))
            ExtendedFloatingActionButton(
                onClick = { model.startScan(append = false) },
                icon = { Icon(Icons.Outlined.DocumentScanner, null) },
                text = { Text("Scan") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }

    if (showNew) ModalBottomSheet(onDismissRequest = { showNew = false }) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text("Add", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            SheetOption(Icons.Outlined.AddPhotoAlternate, "Photos", "Pick pictures of pages. Each page is found, straightened and cleaned up.") {
                showNew = false; photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            SheetOption(Icons.Outlined.PictureAsPdf, "PDF file", "Add an existing PDF to the library.") {
                showNew = false; pdfPicker.launch(arrayOf("application/pdf"))
            }
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${selected.value.size} ${if (selected.value.size == 1) "document" else "documents"}?") },
        text = { Text("They will be removed from this phone. This can't be undone.") },
        confirmButton = {
            TextButton({
                val ids = selected.value
                scope.launch { model.library.delete(ids) }
                selected.value = emptySet(); confirmDelete = false
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } },
    )
}

private fun Set<String>.toggle(id: String) = if (id in this) this - id else this + id

private fun monthOf(date: String): String = date.take(7)

/** Lowercase without accents, so "müller", "muller" and an OCR'd "MULLER" all match. */
private fun plain(s: String): String =
    java.text.Normalizer.normalize(s.lowercase().replace("ß", "ss"), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

@Composable
private fun MonthHeader(month: String) {
    val label = runCatching {
        val ym = YearMonth.parse(month)
        val name = ym.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
        if (ym.year == LocalDate.now().year) name else "$name ${ym.year}"
    }.getOrDefault(month.ifEmpty { "Undated" })
    Text(
        label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun DocRow(model: AppModel, d: Doc, selected: Boolean, modifier: Modifier) {
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
    Row(
        modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(bg).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FileImage(
                model.library.thumbFile(d.id),
                Modifier.size(width = 52.dp, height = 64.dp).clip(RoundedCornerShape(10.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
                maxLong = 300,
            )
            if (selected) Icon(
                Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.Center).size(28.dp).background(MaterialTheme.colorScheme.surface, CircleShape),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(d.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            val meta = listOfNotNull(
                prettyDate(d.date),
                d.category,
                if (d.pages > 1) "${d.pages} pages" else null,
            ).joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        if (d.amountLabel != null) Text(d.amountLabel!!, style = MoneyStyle, color = MaterialTheme.colorScheme.tertiary)
        else Icon(Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp))
    }
}

fun prettyDate(iso: String): String = runCatching {
    val d = LocalDate.parse(iso)
    val pattern = if (d.year == LocalDate.now().year) "EEE, MMM d" else "MMM d, yyyy"
    d.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
}.getOrDefault(iso)

@Composable
private fun EmptyState() {
    Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(96.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Outlined.DocumentScanner, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        Spacer(Modifier.height(16.dp))
        Text("Nothing here yet", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            "Tap Scan to capture a receipt or a whole document, one page after another.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SheetOption(icon: ImageVector, title: String, body: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.SemiBold) },
        supportingContent = { Text(body) },
        leadingContent = {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.combinedClickable(onClick = onClick).padding(horizontal = 8.dp),
    )
}

/** Backup, restore, updates and donations. Only the update check uses the network. */
@Composable
private fun AppMenu(model: AppModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var autoCheck by remember { mutableStateOf(com.example.receiptlocker.Updater.autoCheckEnabled(context)) }
    fun browse(url: String) = runCatching {
        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
    }.onFailure { model.toast("No browser to open $url") }

    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            try {
                val n = context.contentResolver.openOutputStream(uri)!!.use { model.library.exportBackup(it) }
                model.toast("Backed up $n ${if (n == 1) "document" else "documents"}")
            } catch (e: Exception) {
                model.toast("Backup failed")
            }
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                val n = context.contentResolver.openInputStream(uri)!!.use { model.library.importBackup(it) }
                model.toast(if (n == 0) "Nothing new in that backup" else "Restored $n ${if (n == 1) "document" else "documents"}")
            } catch (e: Exception) {
                model.toast("That isn't a Receipt Locker backup")
            }
        }
    }

    Box {
        IconButton({ open = true }) { Icon(Icons.Outlined.MoreVert, "Menu") }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Back up library") },
                leadingIcon = { Icon(Icons.Outlined.SaveAlt, null) },
                onClick = { open = false; backup.launch("ReceiptLocker-backup-${Library.today()}.zip") },
            )
            DropdownMenuItem(
                text = { Text("Restore from backup") },
                leadingIcon = { Icon(Icons.Outlined.Restore, null) },
                onClick = { open = false; restore.launch(arrayOf("application/zip", "application/octet-stream")) },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Live scanner") },
                leadingIcon = { Checkbox(model.useLiveScanner, onCheckedChange = null) },
                onClick = { model.setLiveScanner(!model.useLiveScanner) },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = {
                    Column {
                        Text("Check for updates")
                        Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                leadingIcon = { Icon(Icons.Outlined.SystemUpdate, null) },
                onClick = { open = false; (context as? android.app.Activity)?.let { com.example.receiptlocker.Updater.checkNow(it) } },
            )
            DropdownMenuItem(
                text = { Text("Check automatically") },
                leadingIcon = { Checkbox(autoCheck, onCheckedChange = null) },
                onClick = {
                    autoCheck = !autoCheck
                    com.example.receiptlocker.Updater.setAutoCheck(context, autoCheck)
                },
            )
            DropdownMenuItem(
                text = { Text("Donate") },
                leadingIcon = { Icon(Icons.Outlined.Favorite, null) },
                onClick = { open = false; browse(BuildConfig.DONATE_URL) },
            )
        }
    }
}
