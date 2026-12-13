package com.example.receiptlocker.pdf

import com.example.receiptlocker.ocr.OcrLine
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * Writes a PDF whose pages are JPEG images, with an invisible OCR text layer on top so the file
 * is searchable and its text can be selected/copied in any PDF viewer.
 *
 * JPEGs are embedded as-is (DCTDecode), which keeps files small and makes writing fast;
 * Android's PdfDocument would re-encode them losslessly and produce files several times larger.
 */
object PdfWriter {

    class Page(val jpeg: ByteArray, val widthPx: Int, val heightPx: Int, val lines: List<OcrLine> = emptyList())

    /** Page width in points (A4 width); height follows the image's aspect ratio. */
    private const val PAGE_W = 595.0

    fun write(pages: List<Page>, out: File, title: String? = null) {
        require(pages.isNotEmpty())
        CountingStream(BufferedOutputStream(out.outputStream(), 1 shl 16)).use { s -> writeTo(pages, s, title) }
    }

    private fun writeTo(pages: List<Page>, s: CountingStream, title: String?) {
        val offsets = mutableMapOf<Int, Long>()
        fun obj(n: Int, body: () -> Unit) {
            offsets[n] = s.count
            s.ascii("$n 0 obj\n"); body(); s.ascii("\nendobj\n")
        }

        s.ascii("%PDF-1.4\n"); s.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))

        // 1 catalog, 2 pages, 3 font, 4 info; then 3 objects per page.
        val firstPageObj = 5
        val kids = pages.indices.joinToString(" ") { "${firstPageObj + it * 3} 0 R" }
        obj(1) { s.ascii("<< /Type /Catalog /Pages 2 0 R >>") }
        obj(2) { s.ascii("<< /Type /Pages /Kids [$kids] /Count ${pages.size} >>") }
        obj(3) { s.ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>") }
        obj(4) {
            s.ascii("<< /Producer (Receipt Locker)")
            if (!title.isNullOrBlank()) { s.ascii(" /Title "); s.write(pdfString(title)) }
            s.ascii(" >>")
        }

        pages.forEachIndexed { i, p ->
            val pageObj = firstPageObj + i * 3
            val contentObj = pageObj + 1
            val imageObj = pageObj + 2
            val h = PAGE_W * p.heightPx / p.widthPx
            val content = contentStream(p, PAGE_W, h)
            obj(pageObj) {
                s.ascii(
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${f(PAGE_W)} ${f(h)}] " +
                        "/Resources << /XObject << /Im0 $imageObj 0 R >> /Font << /F1 3 0 R >> >> " +
                        "/Contents $contentObj 0 R >>"
                )
            }
            obj(contentObj) {
                s.ascii("<< /Length ${content.size} >>\nstream\n"); s.write(content); s.ascii("\nendstream")
            }
            obj(imageObj) {
                s.ascii(
                    "<< /Type /XObject /Subtype /Image /Width ${p.widthPx} /Height ${p.heightPx} " +
                        "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${p.jpeg.size} >>\nstream\n"
                )
                s.write(p.jpeg); s.ascii("\nendstream")
            }
        }

        val total = firstPageObj + pages.size * 3
        val xref = s.count
        s.ascii("xref\n0 $total\n0000000000 65535 f \n")
        for (n in 1 until total) s.ascii(String.format(Locale.US, "%010d 00000 n \n", offsets.getValue(n)))
        s.ascii("trailer\n<< /Size $total /Root 1 0 R /Info 4 0 R >>\nstartxref\n$xref\n%%EOF\n")
    }

    private fun contentStream(p: Page, w: Double, h: Double): ByteArray {
        val b = ByteArrayOutputStream()
        fun a(str: String) = b.write(str.toByteArray(Charsets.US_ASCII))
        a("q ${f(w)} 0 0 ${f(h)} 0 0 cm /Im0 Do Q\n")
        if (p.lines.isNotEmpty()) {
            val scale = w / p.widthPx
            a("BT 3 Tr\n")
            for (l in p.lines) {
                val text = l.text.trim()
                if (text.isEmpty() || l.height <= 0) continue
                val boxH = l.height * scale
                val boxW = (l.right - l.left) * scale
                val size = (boxH / 0.93).coerceAtLeast(1.0)
                val natural = size * 0.52 * text.length
                val tz = (100.0 * boxW / natural).coerceIn(10.0, 500.0)
                val x = l.left * scale
                val y = h - l.bottom * scale + 0.21 * size
                a("/F1 ${f(size)} Tf ${f(tz)} Tz 1 0 0 1 ${f(x)} ${f(y)} Tm ")
                b.write(pdfString(text)); a(" Tj\n")
            }
            a("ET\n")
        }
        return b.toByteArray()
    }

    private val winAnsi: Charset = runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)

    /** A literal (string) in WinAnsi, with unmappable characters turned into '?'. */
    private fun pdfString(text: String): ByteArray {
        val enc = winAnsi.newEncoder()
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
            .onMalformedInput(CodingErrorAction.REPLACE)
            .replaceWith(byteArrayOf('?'.code.toByte()))
        val bb = enc.encode(CharBuffer.wrap(text))
        val out = ByteArrayOutputStream()
        out.write('('.code)
        while (bb.hasRemaining()) {
            val c = bb.get().toInt() and 0xFF
            when (c) {
                '('.code, ')'.code, '\\'.code -> { out.write('\\'.code); out.write(c) }
                '\n'.code, '\r'.code -> out.write(' '.code)
                else -> out.write(c)
            }
        }
        out.write(')'.code)
        return out.toByteArray()
    }

    private fun f(v: Double) = String.format(Locale.US, "%.2f", v)

    private class CountingStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L; private set
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        fun ascii(str: String) = write(str.toByteArray(Charsets.US_ASCII))
    }
}
