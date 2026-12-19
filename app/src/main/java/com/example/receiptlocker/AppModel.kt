package com.example.receiptlocker

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.receiptlocker.data.Doc
import com.example.receiptlocker.data.Library
import com.example.receiptlocker.ocr.Ocr
import com.example.receiptlocker.ocr.ReceiptParser
import com.example.receiptlocker.scan.ScanSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import java.io.File

sealed interface Screen {
    data object Library : Screen
    data object Camera : Screen
    data object Review : Screen
    data class Crop(val pageId: String) : Screen
    data class Document(val id: String) : Screen
}

class AppModel(app: Application) : AndroidViewModel(app) {

    init {
        if (!OpenCVLoader.initLocal()) Log.e("AppModel", "OpenCV failed to load")
        Ocr.setup(app)
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { com.example.receiptlocker.scan.PageFinder.setup(app) }
    }

    val library = Library(app)
    val session = ScanSession(app, library)

    val backStack = mutableStateListOf<Screen>(Screen.Library)
    val screen get() = backStack.last()

    private val messages = Channel<String>(Channel.BUFFERED)
    val messageFlow = messages.receiveAsFlow()
    fun toast(text: String) { messages.trySend(text) }

    init {
        viewModelScope.launch {
            library.load()
            indexText()
        }
    }

    fun go(s: Screen) { backStack += s }
    fun back(): Boolean = if (backStack.size > 1) { backStack.removeAt(backStack.lastIndex); true } else false
    fun replaceTop(s: Screen) { backStack[backStack.lastIndex] = s }
    fun home() { while (backStack.size > 1) backStack.removeAt(backStack.lastIndex) }

    fun importPdf(uri: Uri) = viewModelScope.launch {
        try {
            val doc = library.importPdf(uri, ScanSession.suggestDoc(null).copy(title = "Imported"))
            val enriched = withContext(Dispatchers.Default) { ocrPdf(doc) }
            library.update(enriched)
            go(Screen.Document(doc.id))
            toast("PDF added")
        } catch (e: Exception) {
            toast("Couldn't import that PDF")
        }
    }

    /** OCRs the first few pages of a PDF in the library: fills in search text and receipt details. */
    private suspend fun ocrPdf(doc: Doc, fillDetails: Boolean = true): Doc {
        val file = library.pdfFile(doc.id)
        val text = StringBuilder()
        var first: com.example.receiptlocker.ocr.ReceiptInfo? = null
        for (i in 0 until minOf(doc.pages.coerceAtLeast(1), 6)) {
            val bmp = Library.renderPage(file, i, 1600) ?: break
            val lines = Ocr.lines(bmp); bmp.recycle()
            if (i == 0) first = ReceiptParser.parse(lines)
            text.append(ReceiptParser.toRows(lines).joinToString("\n")).append("\n\n")
        }
        var d = doc.copy(text = text.toString().trim())
        if (fillDetails) {
            val s = ScanSession.suggestDoc(first)
            d = d.copy(title = s.title, type = s.type, date = s.date, amount = s.amount, currency = s.currency)
        }
        return d
    }

    /** Older documents have no text for search yet; read them quietly in the background. */
    private suspend fun indexText() = withContext(Dispatchers.Default) {
        for (d in library.docs.value.filter { it.text == null }) {
            try {
                val cur = library.get(d.id) ?: continue
                val text = ocrPdf(cur, fillDetails = false).text
                // Re-read: the user may have edited it meanwhile.
                library.get(d.id)?.let { library.update(it.copy(text = text)) }
            } catch (e: Exception) {
                Log.e("AppModel", "index ${d.id}", e)
            }
        }
    }

    fun shareFile(doc: Doc): File = library.shareCopy(doc)

    /** Opens the camera. [append] adds the new pages to those already in Review. */
    /** Opens the document scanner; set by MainActivity. Null when it can't be used. */
    var openScanner: ((append: Boolean) -> Unit)? = null

    private val scannerPrefs = app.getSharedPreferences("scanner", android.content.Context.MODE_PRIVATE)

    /** Scan with the app's own live scanner (true) or the system document scanner (false). */
    var useLiveScanner by androidx.compose.runtime.mutableStateOf(scannerPrefs.getBoolean("live", true))
        private set

    fun setLiveScanner(on: Boolean) {
        useLiveScanner = on
        scannerPrefs.edit().putBoolean("live", on).apply()
    }

    fun startScan(append: Boolean) {
        if (useLiveScanner) openCamera(append) else openScanner?.invoke(append) ?: openCamera(append)
    }

    /** The app's own live scanner (also used when the system scanner isn't available). */
    fun openCamera(append: Boolean) {
        if (!append) { session.clear(); session.defaultFilter = com.example.receiptlocker.scan.PageFilter.AUTO }
        if (screen == Screen.Review) replaceTop(Screen.Camera) else go(Screen.Camera)
    }

    /** Pages from the document scanner: already found, cropped and straightened. */
    fun addScanned(images: List<Uri>, append: Boolean) {
        if (images.isEmpty()) return
        viewModelScope.launch {
            // The scanner has already cleaned the pages up with the look picked in it: keep that.
            if (!append) { session.clear(); session.defaultFilter = com.example.receiptlocker.scan.PageFilter.ORIGINAL }
            session.addImages(images, detect = false)
            if (session.pages.value.isEmpty()) toast("Couldn't read the scanned pages")
            else if (screen != Screen.Review) go(Screen.Review)
        }
    }

    /** Photos taken in the camera that are still being turned into pages. */
    private val _capturesInProgress = kotlinx.coroutines.flow.MutableStateFlow(0)
    val capturesInProgress: kotlinx.coroutines.flow.StateFlow<Int> = _capturesInProgress

    fun addCapture(file: File, hint: FloatArray? = null) {
        _capturesInProgress.value++
        viewModelScope.launch {
            try { session.addImages(listOf(Uri.fromFile(file)), detect = true, hint = hint) }
            finally { file.delete(); _capturesInProgress.value-- }
        }
    }

    /** Leaves the camera: to Review if there are pages (or some on the way), else back. */
    fun finishCapture() {
        if (session.pages.value.isNotEmpty() || _capturesInProgress.value > 0) replaceTop(Screen.Review) else back()
    }

    /** Pictures picked or shared from elsewhere → pages → Review. */
    fun addPages(images: List<Uri>) {
        if (images.isEmpty()) return
        viewModelScope.launch {
            session.clear(); session.defaultFilter = com.example.receiptlocker.scan.PageFilter.AUTO
            session.addImages(images, detect = true)
            if (session.pages.value.isEmpty()) toast("Couldn't read those pictures")
            else if (screen != Screen.Review) go(Screen.Review)
        }
    }
}
