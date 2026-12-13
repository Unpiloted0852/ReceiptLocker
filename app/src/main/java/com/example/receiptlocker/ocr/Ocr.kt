package com.example.receiptlocker.ocr

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Text recognition with Tesseract, entirely on the phone. The English and German language
 * data ship inside the app (assets/tessdata) and are copied to private storage on first use.
 */
object Ocr {
    private const val LANGS = "eng+deu"
    private lateinit var appContext: Context
    private var api: TessBaseAPI? = null
    private val lock = Mutex()
    private val gaps = Regex(" {3,}")

    fun setup(context: Context) { appContext = context.applicationContext }

    /** Lines with boxes in the bitmap's pixel space; empty on failure. */
    suspend fun lines(bitmap: Bitmap): List<OcrLine> = withContext(Dispatchers.Default) {
        lock.withLock {
            try {
                val t = engine()
                t.setImage(bitmap)
                t.getUTF8Text() // runs the recognition
                val out = ArrayList<OcrLine>()
                val it = t.resultIterator ?: return@withLock emptyList()
                it.begin()
                do {
                    val text = it.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)?.trim().orEmpty().replace(gaps, "   ")
                    if (text.isNotEmpty()) {
                        val r = it.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                        out += OcrLine(text, r.left, r.top, r.right, r.bottom)
                    }
                } while (it.next(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE))
                it.delete()
                t.clear()
                out
            } catch (e: Exception) {
                Log.e("Ocr", "recognition failed", e)
                emptyList()
            }
        }
    }

    private fun engine(): TessBaseAPI {
        api?.let { return it }
        val root = File(appContext.filesDir, "tesseract")
        val data = File(root, "tessdata").apply { mkdirs() }
        for (lang in LANGS.split('+')) {
            val dst = File(data, "$lang.traineddata")
            appContext.assets.openFd("tessdata/$lang.traineddata").use { fd ->
                if (dst.length() != fd.length) {
                    val tmp = File(data, "$lang.tmp")
                    fd.createInputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    tmp.renameTo(dst)
                }
            }
        }
        val t = TessBaseAPI()
        check(t.init(root.absolutePath, LANGS, TessBaseAPI.OEM_LSTM_ONLY)) { "Tesseract init failed" }
        // Read the page as one block of rows, left to right: a receipt's item and its price
        // come out as one line, and lone prices in a right-hand column aren't skipped.
        t.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK
        // Keep word spacing so "TOTAL   12.50" stays readable as one row.
        t.setVariable("preserve_interword_spaces", "1")
        api = t
        return t
    }
}
