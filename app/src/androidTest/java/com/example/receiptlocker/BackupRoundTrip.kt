package com.example.receiptlocker

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.receiptlocker.data.Doc
import com.example.receiptlocker.data.DocType
import com.example.receiptlocker.data.Library
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** A backup brings back exactly what was in the library, and restoring twice adds nothing. */
@RunWith(AndroidJUnit4::class)
class BackupRoundTrip {
    @Test
    fun roundTrip() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val lib = Library(ctx); lib.load()
        lib.delete(lib.docs.value.map { it.id })
        // A tiny one-page PDF made with Android's own PDF writer.
        fun pdf(): File {
            val f = File(ctx.cacheDir, "t-${System.nanoTime()}.pdf")
            val d = android.graphics.pdf.PdfDocument()
            val p = d.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(200, 300, 1).create())
            p.canvas.drawText("test", 20f, 40f, android.graphics.Paint()); d.finishPage(p)
            f.outputStream().use { d.writeTo(it) }; d.close()
            return f
        }
        val a = lib.add(pdf(), Doc(Library.newId(), "Corner Shop", DocType.RECEIPT, "2025-02-11", 4.25, "$", "Groceries", "", 1, 1L, "milk"))
        val b = lib.add(pdf(), Doc(Library.newId(), "Lease", DocType.DOCUMENT, "2025-03-01", null, null, null, "note", 1, 2L, null))
        val zip = ByteArrayOutputStream().also { lib.exportBackup(it) }.toByteArray()

        lib.delete(listOf(a.id, b.id))
        assertEquals(0, lib.docs.value.size)
        assertEquals(2, lib.importBackup(ByteArrayInputStream(zip)))
        assertEquals(setOf(a, b), lib.docs.value.toSet())
        assertEquals(0, lib.importBackup(ByteArrayInputStream(zip)))
        lib.delete(listOf(a.id, b.id))
    }
}
