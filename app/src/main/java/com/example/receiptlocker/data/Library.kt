package com.example.receiptlocker.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * The saved documents: filesDir/library/<id>.pdf, <id>.jpg (first-page thumbnail) and index.json.
 * Version 1 of the app kept bare PDFs in filesDir named Store_yyyy-MM-dd_€12.34.pdf; those are
 * moved in here on first launch.
 */
class Library(private val context: Context) {

    private val dir = File(context.filesDir, "library").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    private val lock = Mutex()

    private val _docs = MutableStateFlow<List<Doc>>(emptyList())
    val docs: StateFlow<List<Doc>> = _docs

    fun pdfFile(id: String) = File(dir, "$id.pdf")
    fun thumbFile(id: String) = File(dir, "$id.jpg")
    fun get(id: String) = _docs.value.firstOrNull { it.id == id }

    suspend fun load() = withContext(Dispatchers.IO) {
        lock.withLock {
            val list = readIndex().toMutableList()
            val migrated = migrateLegacy(list)
            _docs.value = list.sortedForDisplay()
            if (migrated) writeIndex(list)
            // Thumbnails can go missing (e.g. after a restore); rebuild quietly.
            for (d in list) if (!thumbFile(d.id).exists() && pdfFile(d.id).exists()) makeThumbnail(pdfFile(d.id), thumbFile(d.id))
        }
    }

    /** Adds a finished PDF (moved, not copied) to the library. */
    suspend fun add(pdf: File, doc: Doc): Doc = withContext(Dispatchers.IO) {
        lock.withLock {
            val target = pdfFile(doc.id)
            if (!pdf.renameTo(target)) {
                pdf.copyTo(target, overwrite = true); pdf.delete()
            }
            val pages = pageCount(target).takeIf { it > 0 } ?: doc.pages
            makeThumbnail(target, thumbFile(doc.id))
            val saved = doc.copy(pages = pages)
            val list = _docs.value.filterNot { it.id == doc.id } + saved
            writeIndex(list)
            _docs.value = list.sortedForDisplay()
            saved
        }
    }

    /** Copies a PDF from another app (share sheet / picker) in. */
    suspend fun importPdf(uri: Uri, doc: Doc): Doc = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "import-${doc.id}.pdf")
        context.contentResolver.openInputStream(uri)!!.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        add(tmp, doc)
    }

    suspend fun update(doc: Doc) = withContext(Dispatchers.IO) {
        lock.withLock {
            val list = _docs.value.map { if (it.id == doc.id) doc else it }
            writeIndex(list)
            _docs.value = list.sortedForDisplay()
        }
    }

    suspend fun delete(ids: Collection<String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            ids.forEach { pdfFile(it).delete(); thumbFile(it).delete() }
            val list = _docs.value.filterNot { it.id in ids }
            writeIndex(list)
            _docs.value = list
        }
    }

    /**
     * Writes the whole library (every PDF and its details) as one zip file: the user's own
     * backup, since nothing is backed up anywhere else.
     */
    suspend fun exportBackup(out: java.io.OutputStream): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val list = _docs.value
            java.util.zip.ZipOutputStream(out.buffered()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("index.json"))
                zip.write(JSONArray().apply { list.forEach { put(it.toJson()) } }.toString().toByteArray())
                zip.closeEntry()
                for (d in list) {
                    val f = pdfFile(d.id)
                    if (!f.exists()) continue
                    zip.putNextEntry(java.util.zip.ZipEntry("docs/${d.id}.pdf"))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            list.size
        }
    }

    /**
     * Restores a backup made by [exportBackup]. Documents already in the library are kept as
     * they are; only missing ones are added. Returns how many were added.
     */
    suspend fun importBackup(input: java.io.InputStream): Int = withContext(Dispatchers.IO) {
        val work = File(context.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            var index: List<Doc> = emptyList()
            val safe = Regex("[A-Za-z0-9-]{1,40}")
            java.util.zip.ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    when {
                        e.name == "index.json" -> {
                            val arr = JSONArray(zip.readBytes().toString(Charsets.UTF_8))
                            index = (0 until arr.length()).map { Doc.fromJson(arr.getJSONObject(it)) }
                        }
                        e.name.startsWith("docs/") && e.name.endsWith(".pdf") -> {
                            val id = e.name.removePrefix("docs/").removeSuffix(".pdf")
                            if (id.matches(safe)) File(work, "$id.pdf").outputStream().use { zip.copyTo(it) }
                        }
                    }
                }
            }
            require(index.isNotEmpty() || work.list().isNullOrEmpty()) { "not a Receipt Locker backup" }
            lock.withLock {
                val have = _docs.value.map { it.id }.toSet()
                val added = index.filter { it.id !in have && it.id.matches(safe) && File(work, "${it.id}.pdf").exists() }
                for (d in added) {
                    File(work, "${d.id}.pdf").copyTo(pdfFile(d.id), overwrite = true)
                    makeThumbnail(pdfFile(d.id), thumbFile(d.id))
                }
                val list = _docs.value + added
                writeIndex(list)
                _docs.value = list.sortedForDisplay()
                added.size
            }
        } finally {
            work.deleteRecursively()
        }
    }

    /** A copy named after the document, so whoever receives it sees "Corner Shop 2025-02-11.pdf". */
    fun shareCopy(doc: Doc): File {
        val shareDir = File(context.cacheDir, "share").apply { mkdirs() }
        shareDir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.delete() }
        val out = File(shareDir, fileNameFor(doc))
        pdfFile(doc.id).copyTo(out, overwrite = true)
        return out
    }

    /** Saves a copy to Downloads/Receipt Locker. Returns the name used. */
    suspend fun exportToDownloads(doc: Doc): String = withContext(Dispatchers.IO) {
        val name = fileNameFor(doc)
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Receipt Locker")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create the file")
            context.contentResolver.openOutputStream(uri)!!.use { out -> pdfFile(doc.id).inputStream().use { it.copyTo(out) } }
        } else {
            @Suppress("DEPRECATION")
            val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Receipt Locker").apply { mkdirs() }
            pdfFile(doc.id).copyTo(File(d, name), overwrite = true)
        }
        name
    }

    fun fileNameFor(doc: Doc): String {
        val base = listOfNotNull(doc.title, doc.date.ifEmpty { null }, doc.amountLabel)
            .joinToString(" ")
            .replace(Regex("[\\\\/:*?\"<>|]"), "")
            .trim()
            .ifEmpty { "Scan" }
        return "$base.pdf"
    }

    // ---------------------------------------------------------------- storage

    private fun readIndex(): List<Doc> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(indexFile.readText())
            (0 until arr.length()).map { Doc.fromJson(arr.getJSONObject(it)) }.filter { pdfFile(it.id).exists() }
        } catch (e: Exception) {
            Log.e(TAG, "index unreadable", e)
            // Keep the damaged file for inspection rather than losing it on the next write.
            indexFile.copyTo(File(dir, "index.broken-${System.currentTimeMillis()}.json"), overwrite = true)
            emptyList()
        }
    }

    private fun writeIndex(list: List<Doc>) {
        val arr = JSONArray().apply { list.forEach { put(it.toJson()) } }
        val tmp = File(dir, "index.json.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(indexFile)) { indexFile.delete(); tmp.renameTo(indexFile) }
    }

    private fun migrateLegacy(list: MutableList<Doc>): Boolean {
        // Version 1 left thumbnails behind when receipts were deleted; they are all rebuilt here.
        context.filesDir.listFiles { f -> f.isFile && f.name.endsWith("_thumb.png") }?.forEach { it.delete() }
        val legacy = context.filesDir.listFiles { f -> f.isFile && f.name.endsWith(".pdf", true) } ?: return false
        if (legacy.isEmpty()) return false
        for (f in legacy) {
            try {
                val doc = parseLegacyName(f.name.removeSuffix(".pdf"), f.lastModified())
                val target = pdfFile(doc.id)
                if (!f.renameTo(target)) continue
                File(context.filesDir, f.name.removeSuffix(".pdf") + "_thumb.png").delete()
                makeThumbnail(target, thumbFile(doc.id))
                list += doc.copy(pages = pageCount(target).coerceAtLeast(1))
                // Write after every file: if we die halfway, nothing is orphaned.
                writeIndex(list)
            } catch (e: Exception) {
                Log.e(TAG, "migrate ${f.name}", e)
            }
        }
        return true
    }

    private fun List<Doc>.sortedForDisplay() =
        sortedWith(compareByDescending<Doc> { it.date }.thenByDescending { it.createdAt })

    companion object {
        private const val TAG = "Library"

        fun newId(): String = UUID.randomUUID().toString().take(13)

        fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        /** "CORNER SHOP_2025-02-11_$4.25" → title CORNER SHOP, date, amount 4.25 in $. */
        fun parseLegacyName(base: String, modified: Long): Doc {
            val parts = base.split("_")
            val dateIdx = parts.indexOfFirst { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
            val title = (if (dateIdx > 0) parts.subList(0, dateIdx).joinToString(" ") else base.replace('_', ' ')).trim()
            val date = if (dateIdx >= 0) parts[dateIdx]
            else SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(modified))
            var amount: Double? = null
            var currency: String? = null
            if (dateIdx >= 0) {
                parts.drop(dateIdx + 1).firstOrNull()?.let { p ->
                    val m = Regex("([$€£¥₹]?)([0-9]+(?:[.,][0-9]{2})?)").find(p)
                    if (m != null) {
                        currency = m.groupValues[1].ifEmpty { null }
                        amount = m.groupValues[2].replace(',', '.').toDoubleOrNull()
                    }
                }
            }
            return Doc(
                id = newId(),
                title = title.ifEmpty { "Receipt" },
                type = if (dateIdx >= 0) DocType.RECEIPT else DocType.DOCUMENT,
                date = date,
                amount = amount,
                currency = currency,
                createdAt = modified,
            )
        }

        fun pageCount(pdf: File): Int = try {
            ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { it.pageCount }
            }
        } catch (e: Exception) { 0 }

        fun makeThumbnail(pdf: File, out: File) {
            try {
                val bmp = renderPage(pdf, 0, 360) ?: return
                out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                bmp.recycle()
            } catch (e: Exception) {
                Log.e(TAG, "thumb ${pdf.name}", e)
            }
        }

        /** Renders one page at the given pixel width, on white. */
        fun renderPage(pdf: File, index: Int, width: Int): Bitmap? =
            ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    if (index >= r.pageCount) return null
                    r.openPage(index).use { page ->
                        val h = (page.height.toFloat() / page.width * width).toInt().coerceIn(1, width * 6)
                        val bmp = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
    }
}
