package com.example.receiptlocker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.receiptlocker.AppModel
import com.example.receiptlocker.Screen
import com.example.receiptlocker.scan.PageFilter
import com.example.receiptlocker.scan.ScanPage
import com.example.receiptlocker.scan.ScanSession
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(model: AppModel) {
    val session = model.session
    val pages by session.pages.collectAsState()
    val info by session.info.collectAsState()
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf<String?>(null) }
    var details by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf<ScanSession.Progress?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var allFilter by remember { mutableStateOf(session.defaultFilter) }
    BackHandler(enabled = !confirmDiscard && saving == null) { if (pages.isEmpty()) model.home() else confirmDiscard = true }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ confirmDiscard = true }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text("Review", style = MaterialTheme.typography.titleLarge)
                Text(
                    "${pages.size} ${if (pages.size == 1) "page" else "pages"}",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton({ model.startScan(append = true) }) {
                Icon(Icons.Outlined.DocumentScanner, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Add")
            }
            Spacer(Modifier.width(8.dp))
        }

        // Look for all pages at once.
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(PageFilter.entries) { f ->
                FilterChip(selected = allFilter == f, onClick = { allFilter = f; session.setFilter(null, f) }, label = { Text(f.label) })
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.weight(1f),
        ) {
            itemsIndexed(pages, key = { _, p -> p.id }) { i, p ->
                PageTile(i, p, Modifier.animateItem().clickable { open = p.id })
            }
        }

        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            Button(
                onClick = { details = true },
                enabled = pages.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) { Text("Save PDF", style = MaterialTheme.typography.titleMedium) }
        }
    }

    open?.let { id ->
        val idx = pages.indexOfFirst { it.id == id }
        if (idx < 0) { open = null; return@let }
        PageSheet(
            index = idx, count = pages.size, page = pages[idx],
            onDismiss = { open = null },
            onRotate = { session.rotate(id) },
            onCrop = { open = null; model.go(Screen.Crop(id)) },
            onDelete = { session.remove(id); open = null },
            onMove = { d -> session.move(idx, idx + d) },
            onFilter = { session.setFilter(id, it) },
        )
    }

    if (details) DetailsSheet(
        doc = remember(info) { ScanSession.suggestDoc(info) },
        heading = "Save ${pages.size} ${if (pages.size == 1) "page" else "pages"}",
        saveLabel = "Save",
        onDismiss = { details = false },
        onSave = { d ->
            details = false
            saving = ScanSession.Progress(0, pages.size)
            scope.launch {
                try {
                    val saved = session.save(d) { saving = it }
                    model.home(); model.go(Screen.Document(saved.id))
                    model.toast("Saved ${saved.title}")
                } catch (e: Exception) {
                    model.toast("Saving failed: ${e.message}")
                } finally {
                    saving = null
                }
            }
        },
    )

    saving?.let { p ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Making your PDF") },
            text = {
                Column {
                    LinearProgressIndicator(progress = { if (p.total == 0) 0f else p.done.toFloat() / p.total }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text(if (p.done < p.total) "Reading page ${p.done + 1} of ${p.total}" else "Writing file…")
                }
            },
            confirmButton = {},
        )
    }

    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text("Discard this scan?") },
        text = { Text("The ${pages.size} captured pages will be thrown away.") },
        confirmButton = { TextButton({ confirmDiscard = false; session.clear(); model.home() }) { Text("Discard", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirmDiscard = false }) { Text("Keep") } },
    )
}

@Composable
private fun PageTile(index: Int, p: ScanPage, modifier: Modifier) {
    Column(modifier) {
        Box {
            FileImage(
                p.preview,
                Modifier.fillMaxWidth().aspectRatio(0.72f).clip(RoundedCornerShape(12.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)),
                maxLong = 800, version = p.version, contentScale = ContentScale.Fit, alignment = Alignment.Center,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text("${index + 1}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageSheet(
    index: Int, count: Int, page: ScanPage,
    onDismiss: () -> Unit, onRotate: () -> Unit, onCrop: () -> Unit, onDelete: () -> Unit,
    onMove: (Int) -> Unit, onFilter: (PageFilter) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding()) {
            Text("Page ${index + 1} of $count", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            FileImage(
                page.preview,
                Modifier.fillMaxWidth().heightIn(max = 380.dp).aspectRatio(0.8f).clip(RoundedCornerShape(12.dp)),
                maxLong = 1600, version = page.version, contentScale = ContentScale.Fit, alignment = Alignment.Center,
            )
            Spacer(Modifier.height(12.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(PageFilter.entries) { f -> FilterChip(selected = page.filter == f, onClick = { onFilter(f) }, label = { Text(f.label) }) }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Action(Icons.AutoMirrored.Outlined.ArrowBack, "Earlier", index > 0) { onMove(-1) }
                Action(Icons.Outlined.RotateRight, "Rotate", true, onRotate)
                Action(Icons.Outlined.Crop, "Crop", true, onCrop)
                Action(Icons.Outlined.Delete, "Delete", true, onDelete)
                Action(Icons.AutoMirrored.Outlined.ArrowForward, "Later", index < count - 1) { onMove(1) }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick, enabled = enabled) { Icon(icon, label) }
        Text(label, style = MaterialTheme.typography.labelMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline, fontWeight = FontWeight.Medium)
    }
}

