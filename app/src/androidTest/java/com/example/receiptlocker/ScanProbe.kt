package com.example.receiptlocker

import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.receiptlocker.data.Library
import com.example.receiptlocker.scan.PageImage
import com.example.receiptlocker.scan.ScanSession
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import java.io.File

/**
 * Developer probe, not a regular test: runs the photo pipeline (find page, straighten, clean)
 * on the pictures in the app's external files "probe" folder and writes the finished pages,
 * exactly as they'd go into the PDF, to "probe-out". Never touches the library.
 * Run with `am instrument -w -e class com.example.receiptlocker.ScanProbe ...`.
 */
@RunWith(AndroidJUnit4::class)
class ScanProbe {
    @Test
    fun run() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        OpenCVLoader.initLocal()
        val input = File(ctx.getExternalFilesDir(null), "probe")
        val out = File(ctx.getExternalFilesDir(null), "probe-out").apply { deleteRecursively(); mkdirs() }
        for (f in input.listFiles()?.sortedBy { it.name }.orEmpty()) {
            com.example.receiptlocker.ocr.Ocr.setup(ctx)
            val session = ScanSession(ctx, Library(ctx))
            session.clear()
            session.addImages(listOf(Uri.fromFile(f)), detect = true)
            session.pages.value.forEachIndexed { i, p ->
                val m = session.renderFinal(p)
                PageImage.writeJpeg(m, File(out, "${f.nameWithoutExtension}-${i + 1}.jpg"), 92)
                val bmp = PageImage.toBitmap(m); m.release()
                val t0 = System.currentTimeMillis()
                val lines = com.example.receiptlocker.ocr.Ocr.lines(bmp); bmp.recycle()
                val ms = System.currentTimeMillis() - t0
                val info = com.example.receiptlocker.ocr.ReceiptParser.parse(lines)
                File(out, "${f.nameWithoutExtension}-${i + 1}.txt").writeText(
                    "ocr ${ms}ms, ${lines.size} lines\nstore=${info.store} amount=${info.amount} ${info.currency} date=${info.date} receipt=${info.looksLikeReceipt}\n\n" +
                        com.example.receiptlocker.ocr.ReceiptParser.toRows(lines).joinToString("\n") +
                        "\n\nraw:\n" + lines.joinToString("\n") { "[${it.left},${it.top},${it.right},${it.bottom}] ${it.text}" },
                )
            }
            Log.i("ScanProbe", "${f.name}: ${session.pages.value.size} pages")
            session.clear()
        }
    }
}
