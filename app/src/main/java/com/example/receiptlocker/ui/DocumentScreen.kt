package com.example.receiptlocker.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.receiptlocker.AppModel
import com.example.receiptlocker.data.Doc
import com.example.receiptlocker.data.DocType
import com.example.receiptlocker.data.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DocumentScreen(model: AppModel, id: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val docs by model.library.docs.collectAsState()
    val doc = docs.firstOrNull { it.id == id } ?: run { LaunchedEffect(Unit) { model.back() }; return }
    var editing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showText by remember { mutableStateOf(false) }
    val pager = rememberPagerState { doc.pages.coerceAtLeast(1) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ model.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text(doc.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            IconButton({ editing = true }) { Icon(Icons.Outlined.Edit, "Edit details") }
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            // ---- pages
            HorizontalPager(
                pager,
                contentPadding = PaddingValues(horizontal = 40.dp),
                pageSpacing = 16.dp,
                modifier = Modifier.fillMaxWidth().height(440.dp),
            ) { i ->
                PdfPage(model.library, doc, i, Modifier.fillMaxSize().clickable { openPdf(context, model, doc) })
            }
            if (doc.pages > 1) Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.Center) {
                repeat(doc.pages.coerceAtMost(20)) { i ->
                    Box(
                        Modifier.padding(3.dp).size(if (pager.currentPage == i) 8.dp else 6.dp).clip(CircleShape)
                            .background(if (pager.currentPage == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                    )
                }
            }

            // ---- actions
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundAction(Icons.Outlined.Share, "Share") {
                    val f = model.shareFile(doc)
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", f)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, "Share ${doc.title}"))
                }
                RoundAction(Icons.AutoMirrored.Outlined.OpenInNew, "Open") { openPdf(context, model, doc) }
                RoundAction(Icons.Outlined.Download, "Downloads") {
                    scope.launch {
                        try { model.toast("Saved to Downloads/Receipt Locker/${model.library.exportToDownloads(doc)}") }
                        catch (e: Exception) { model.toast("Couldn't save to Downloads") }
                    }
                }
                RoundAction(Icons.Outlined.Delete, "Delete") { confirmDelete = true }
            }

            // ---- details
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
            ) {
                Column(Modifier.padding(vertical = 8.dp)) {
                    Field("Type", doc.type.label)
                    Field("Date", prettyDate(doc.date))
                    if (doc.type == DocType.RECEIPT) Field("Total", doc.amountLabel ?: "—", money = true)
                    Field("Category", doc.category ?: "—")
                    Field("Pages", "${doc.pages}")
                    if (doc.notes.isNotBlank()) Field("Notes", doc.notes)
                }
            }

            // ---- recognised text
            if (!doc.text.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.padding(16.dp).fillMaxWidth().animateContentSize(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Text in this document", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            IconButton({
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                    .setPrimaryClip(ClipData.newPlainText(doc.title, doc.text))
                                model.toast("Text copied")
                            }) { Icon(Icons.Outlined.ContentCopy, "Copy text") }
                        }
                        Text(
                            doc.text!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (showText) Int.MAX_VALUE else 6,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton({ showText = !showText }) { Text(if (showText) "Show less" else "Show all") }
                    }
                }
            }
            Spacer(Modifier.navigationBarsPadding().height(24.dp))
        }
    }

    if (editing) DetailsSheet(
        doc = doc, heading = "Details", saveLabel = "Save changes",
        onDismiss = { editing = false },
        onSave = { d -> editing = false; scope.launch { model.library.update(d) } },
    )

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${doc.title}?") },
        text = { Text("It will be removed from this phone. This can't be undone.") },
        confirmButton = {
            TextButton({
                confirmDelete = false
                scope.launch { model.library.delete(listOf(doc.id)) }
                model.back()
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } },
    )
}

private fun openPdf(context: Context, model: AppModel, doc: Doc) {
    val f = model.shareFile(doc)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", f)
    val view = Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, "application/pdf"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    try { context.startActivity(view) } catch (e: Exception) { model.toast("No PDF viewer installed") }
}

@Composable
private fun PdfPage(library: Library, doc: Doc, index: Int, modifier: Modifier) {
    var bmp by remember(doc.id, index) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(doc.id, index) {
        bmp = withContext(Dispatchers.IO) { runCatching { Library.renderPage(library.pdfFile(doc.id), index, 1100) }.getOrNull() }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) CircularProgressIndicator()
        else Image(
            b.asImageBitmap(), "Page ${index + 1}",
            contentScale = ContentScale.Fit,
            modifier = Modifier.aspectRatio(b.width.toFloat() / b.height, matchHeightConstraintsFirst = b.height > b.width)
                .shadow(6.dp, RoundedCornerShape(6.dp)).clip(RoundedCornerShape(6.dp)).background(Color.White),
        )
    }
}

@Composable
private fun RoundAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(8.dp)) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun Field(label: String, value: String, money: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(96.dp))
        Text(
            value,
            style = if (money) MoneyStyle else MaterialTheme.typography.bodyLarge,
            color = if (money) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
        )
    }
}
