package com.example.receiptlocker

import com.example.receiptlocker.data.DocType
import com.example.receiptlocker.data.Library
import com.example.receiptlocker.ocr.OcrLine
import com.example.receiptlocker.ocr.ReceiptParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReceiptParserTest {
    private val today = LocalDate.of(2026, 12, 9)

    /** Builds OCR lines: each entry is one row; "|" splits it into a left and a right block. */
    private fun lines(vararg rows: String): List<OcrLine> = rows.flatMapIndexed { i, r ->
        val top = 100 + i * 40
        val parts = r.split("|")
        if (parts.size == 1) listOf(OcrLine(r, 20, top, 20 + r.length * 12, top + 30))
        else listOf(OcrLine(parts[0], 20, top, 300, top + 30), OcrLine(parts[1], 600, top + 3, 760, top + 31))
    }

    @Test fun germanSupermarket() {
        val r = ReceiptParser.parse(lines(
            "REWE", "Hauptstr. 12", "Milch 1,5%|1,19", "Brot|2,49", "SUMME|EUR 3,68", "Geg. Girocard|3,68", "Datum: 14.11.2026 18:22",
        ), today)
        assertEquals("REWE", r.store)
        assertEquals(3.68, r.amount!!, 0.001)
        assertEquals("€", r.currency)
        assertEquals(LocalDate.of(2026, 11, 14), r.date)
        assertTrue(r.looksLikeReceipt)
    }

    @Test fun usReceiptTotalOnSameRowAsLabel() {
        val r = ReceiptParser.parse(lines(
            "TRADER JOE'S", "BANANAS|0.29", "COFFEE|8.99", "SUBTOTAL|9.28", "TAX|0.74", "TOTAL|$10.02", "VISA|$10.02", "12/03/2026 10:15",
        ), today)
        assertEquals(10.02, r.amount!!, 0.001)
        assertEquals("$", r.currency)
        assertEquals(LocalDate.of(2026, 12, 3), r.date)
    }

    @Test fun thousandsSeparators() {
        assertEquals(listOf(1234.56), ReceiptParser.amountsIn("Total 1.234,56"))
        assertEquals(listOf(1234.56), ReceiptParser.amountsIn("Total 1,234.56"))
        assertEquals(emptyList<Double>(), ReceiptParser.amountsIn("Datum 14.11.2026"))
    }

    @Test fun ignoresFutureDates() {
        val r = ReceiptParser.parse(lines("Shop", "Valid until 2027-05-01", "Date 2026-06-01", "TOTAL|5.00"), today)
        assertEquals(LocalDate.of(2026, 6, 1), r.date)
    }

    @Test fun letterIsNotAReceipt() {
        val r = ReceiptParser.parse(lines("Dear customer,", "your contract renews next month.", "Kind regards"), today)
        assertFalse(r.looksLikeReceipt)
        assertNull(r.amount)
    }

    @Test fun legacyFileNames() {
        val a = Library.parseLegacyName("CORNER SHOP_2025-02-11_$4.25", 0)
        assertEquals("CORNER SHOP", a.title); assertEquals("2025-02-11", a.date); assertEquals(4.25, a.amount!!, 0.001); assertEquals("$", a.currency)
        assertEquals(DocType.RECEIPT, a.type)
        val b = Library.parseLegacyName("GARAGE_2025-05-03_€120.00", 0)
        assertEquals("GARAGE", b.title); assertEquals(120.0, b.amount!!, 0.001); assertEquals("€", b.currency)
        val c = Library.parseLegacyName("CarManual", 0)
        assertEquals("CarManual", c.title); assertEquals(DocType.DOCUMENT, c.type); assertNull(c.amount)
        val d = Library.parseLegacyName("AB12CD345_2025-04-17", 0)
        assertEquals("AB12CD345", d.title); assertNull(d.amount)
    }
}
