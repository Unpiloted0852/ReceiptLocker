package com.example.receiptlocker.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.example.receiptlocker.data.Doc
import com.example.receiptlocker.data.DocType
import com.example.receiptlocker.data.Library
import com.example.receiptlocker.ocr.Ocr
import com.example.receiptlocker.ocr.OcrLine
import com.example.receiptlocker.ocr.ReceiptInfo
import com.example.receiptlocker.ocr.ReceiptParser
import com.example.receiptlocker.pdf.PdfWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import org.opencv.core.Size
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

/** One page in the scan being assembled. Files live in cache/scan/. */
data class ScanPage(
    val id: String,
    /** The whole upright frame, kept so the crop can be adjusted later. */
    val frame: File,
    val frameW: Int,
    val frameH: Int,
    /** Corners in frame pixels. */
    val quad: FloatArray,
    /** Perspective-corrected, unfiltered page. */
    val page: File,
    /** Small filtered preview for the UI. */
    val preview: File,
    val rotation: Int = 0,
    val filter: PageFilter = PageFilter.AUTO,
    /** Bumped whenever the files change, so the UI reloads them. */
    val version: Int = 0,
)

/**
 * The pages of the scan in progress, and the work of turning captures into files and the
 * finished pages into a PDF. Heavy work runs on one background thread, in order.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanSession(private val context: Context, private val library: Library) {

    private val dir get() = File(context.cacheDir, "scan").apply { mkdirs() }
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + worker)

    private val _pages = MutableStateFlow<List<ScanPage>>(emptyList())
    val pages: StateFlow<List<ScanPage>> = _pages

    /** OCR of page 1, started as soon as there is one, for the details form. */
    private val _info = MutableStateFlow<ReceiptInfo?>(null)
    val info: StateFlow<ReceiptInfo?> = _info
    private var infoFor: String? = null

    var defaultFilter = PageFilter.AUTO

    fun clear() {
        _pages.value = emptyList(); _info.value = null; infoFor = null
        dir.listFiles()?.forEach { it.delete() }
    }

    // ---------------------------------------------------------------- capture

    /**
     * Adds pictures (camera photos or picked pictures), finding the page in each when [detect].
     * [filter] overrides the default look for these pages. [hint] is the page outline the live
     * scanner showed (as fractions of the picture), which wins when detection disagrees with it.
     */
    suspend fun addImages(uris: List<Uri>, detect: Boolean, filter: PageFilter? = null, hint: FloatArray? = null) = withContext(worker) {
        for (uri in uris) {
            try {
                val bmp = decodeUpright(uri, 3000) ?: continue
                val rgba = PageImage.fromBitmap(bmp); bmp.recycle()
                val quad = if (detect) detectQuad(rgba, hint) else null
                val page = makePage(rgba, quad ?: Quad.full(rgba.cols() - 1.0, rgba.rows() - 1.0), filter ?: defaultFilter)
                rgba.release()
                _pages.update { it + page }
            } catch (e: Exception) {
                Log.e(TAG, "image $uri", e)
            }
        }
        refreshInfo()
    }

    // ------------------------------------------------------------------ edits

    fun remove(id: String) = _pages.update { list -> list.filterNot { it.id == id } }

    fun move(from: Int, to: Int) = _pages.update { list ->
        if (from !in list.indices || to !in list.indices) list
        else list.toMutableList().also { it.add(to, it.removeAt(from)) }
    }

    fun rotate(id: String) = edit(id) { it.copy(rotation = (it.rotation + 90) % 360) }

    fun setFilter(id: String?, filter: PageFilter) {
        if (id == null) {
            defaultFilter = filter
            _pages.value.forEach { p -> edit(p.id) { it.copy(filter = filter) } }
        } else edit(id) { it.copy(filter = filter) }
    }

    fun setQuad(id: String, quad: FloatArray) = scope.launch {
        val p = _pages.value.firstOrNull { it.id == id } ?: return@launch
        val frame = PageImage.readJpeg(p.frame)
        val warped = PageImage.warp(frame, Quad.fromFloats(quad), PAGE_MAX); frame.release()
        PageImage.writeJpeg(warped, p.page, 92); warped.release()
        replace(p.copy(quad = quad))
        if (_pages.value.firstOrNull()?.id == id) { infoFor = null; refreshInfo() }
    }

    private fun edit(id: String, change: (ScanPage) -> ScanPage) = scope.launch {
        val p = _pages.value.firstOrNull { it.id == id } ?: return@launch
        replace(change(p))
    }

    private fun replace(p: ScanPage) {
        writePreview(p)
        _pages.update { list -> list.map { if (it.id == p.id) p.copy(version = p.version + 1) else it } }
    }

    // ------------------------------------------------------------------- save

    class Progress(val done: Int, val total: Int)

    /** Builds the PDF (with a searchable text layer) and adds it to the library. */
    suspend fun save(doc: Doc, onProgress: (Progress) -> Unit): Doc = withContext(worker) {
        val pages = _pages.value
        require(pages.isNotEmpty())
        val out = ArrayList<PdfWriter.Page>()
        val text = StringBuilder()
        pages.forEachIndexed { i, p ->
            onProgress(Progress(i, pages.size))
            val final = renderFinal(p)
            val bmp = PageImage.toBitmap(final)
            val lines = Ocr.lines(bmp)
            bmp.recycle()
            out += PdfWriter.Page(PageImage.encodeJpeg(final, 86), final.cols(), final.rows(), lines)
            final.release()
            if (lines.isNotEmpty()) text.append(ReceiptParser.toRows(lines).joinToString("\n")).append("\n\n")
        }
        onProgress(Progress(pages.size, pages.size))
        val tmp = File(context.cacheDir, "out-${doc.id}.pdf")
        PdfWriter.write(out, tmp, doc.title)
        val saved = library.add(tmp, doc.copy(pages = pages.size, text = text.toString().trim()))
        clear()
        saved
    }

    /** The page as it will appear in the PDF. */
    fun renderFinal(p: ScanPage): Mat {
        val page = PageImage.readJpeg(p.page)
        val filtered = PageImage.applyFilter(page, p.filter); page.release()
        val rotated = PageImage.rotate(filtered, p.rotation); filtered.release()
        return rotated
    }

    // ----------------------------------------------------------------- helpers

    private fun makePage(upright: Mat, detected: Quad, filter: PageFilter): ScanPage {
        // Trim the sliver of table along detected edges; a whole picture stays whole.
        val whole = detected.area() >= (upright.cols() - 1.0) * (upright.rows() - 1.0) * 0.999
        val quad = if (whole) detected else detected.inset(0.005)
        val id = UUID.randomUUID().toString().take(8)
        val frameFile = File(dir, "$id-frame.jpg")
        val pageFile = File(dir, "$id-page.jpg")
        val prevFile = File(dir, "$id-prev.jpg")
        // Keep the frame at a size that's still sharp enough to re-crop.
        val frame = PageImage.resizeMaxLong(upright, FRAME_MAX)
        val fs = frame.cols().toDouble() / upright.cols()
        val fq = quad.scaled(fs)
        PageImage.writeJpeg(frame, frameFile, 90)
        // Crop from the full-resolution image for the best quality.
        val warped = PageImage.warp(upright, quad, PAGE_MAX)
        PageImage.writeJpeg(warped, pageFile, 92)
        warped.release()
        val p = ScanPage(id, frameFile, frame.cols(), frame.rows(), fq.toFloats(), pageFile, prevFile,
            filter = filter)
        frame.release()
        writePreview(p)
        return p
    }

    private fun writePreview(p: ScanPage) {
        // Clean up at full resolution, exactly like the saved PDF, then shrink once with area
        // averaging: filtering a shrunken page makes small text look jagged and blotchy.
        val page = PageImage.readJpeg(p.page)
        val f = PageImage.applyFilter(page, p.filter); page.release()
        val small = PageImage.resizeMaxLong(f, PREVIEW_MAX); f.release()
        val r = PageImage.rotate(small, p.rotation); small.release()
        PageImage.writeJpeg(r, p.preview, 90); r.release()
    }

    private fun detectQuad(rgba: Mat, hint: FloatArray? = null): Quad? {
        val s = 480.0 / maxOf(rgba.cols(), rgba.rows())
        val small = Mat(); Imgproc.resize(rgba, small, Size(), s, s, Imgproc.INTER_AREA)
        val gray = Mat(); Imgproc.cvtColor(small, gray, Imgproc.COLOR_RGBA2GRAY); small.release()
        val rgb = Mat(); Imgproc.resize(rgba, rgb, Size(gray.cols().toDouble(), gray.rows().toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.cvtColor(rgb, rgb, Imgproc.COLOR_RGBA2RGB)
        val r = PageFinder.find(rgb, gray, tryRotations = true)
        rgb.release()
        val hinted = hint?.let { h -> Quad.fromFloats(FloatArray(8) { i -> h[i] * if (i % 2 == 0) gray.cols() else gray.rows() }) }
        val diag = kotlin.math.hypot(gray.cols().toDouble(), gray.rows().toDouble())
        gray.release()
        // What the live scanner outlined is what the user framed: keep it unless detection agrees.
        val rough = when {
            hinted == null -> r?.quad
            r != null && r.quad.moveFrom(hinted, diag) < 0.04 -> r.quad
            else -> hinted
        } ?: return null
        // Snap onto the real edges on a ~2000 px copy.
        val k = 2000.0 / maxOf(rgba.cols(), rgba.rows())
        val big = Mat(); Imgproc.resize(rgba, big, Size(), k, k, Imgproc.INTER_AREA)
        val bg = Mat(); Imgproc.cvtColor(big, bg, Imgproc.COLOR_RGBA2GRAY); big.release()
        val exact = PageDetector.refine(bg, rough.scaled(k / s)); bg.release()
        return exact.scaled(1 / k)
    }

    /**
     * Scores a camera shot for the live scanner: how sharp the page is (at a size where blur
     * shows), and its fingerprint (to check two shots show the same page).
     */
    fun scoreShot(file: java.io.File, hint: FloatArray): Pair<Double, FloatArray>? {
        val bmp = decodeUpright(Uri.fromFile(file), 1600) ?: return null
        val rgba = PageImage.fromBitmap(bmp); bmp.recycle()
        val gray = Mat(); Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY); rgba.release()
        fun quadFor(m: Mat) = Quad.fromFloats(FloatArray(8) { i -> hint[i] * if (i % 2 == 0) m.cols() else m.rows() })
        val sharp = LiveTracker.sharpness(gray, quadFor(gray), 750, 1000)
        val k = 480.0 / maxOf(gray.cols(), gray.rows())
        val small = Mat(); Imgproc.resize(gray, small, Size(), k, k, Imgproc.INTER_AREA); gray.release()
        val q = quadFor(small)
        val sig = LiveTracker.signature(small, runCatching { PageDetector.refine(small, q) }.getOrDefault(q))
        small.release()
        return sharp to sig
    }

    private fun decodeUpright(uri: Uri, maxLong: Int): Bitmap? {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxLong) sample *= 2
        val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val deg = try { cr.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0 } catch (e: Exception) { 0 }
        if (deg == 0) return bmp
        val m = android.graphics.Matrix().apply { postRotate(deg.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
    }

    private fun refreshInfo() {
        val first = _pages.value.firstOrNull() ?: return
        if (infoFor == "${first.id}:${first.version}") return
        infoFor = "${first.id}:${first.version}"
        scope.launch {
            val m = renderFinal(first)
            val bmp = PageImage.toBitmap(m); m.release()
            val lines: List<OcrLine> = Ocr.lines(bmp)
            bmp.recycle()
            _info.value = ReceiptParser.parse(lines)
        }
    }

    companion object {
        private const val TAG = "ScanSession"
        const val FRAME_MAX = 2400
        const val PAGE_MAX = 2400.0
        /** Long side of the on-screen preview of a page. */
        const val PREVIEW_MAX = 1600

        /** A starting point for the details form from what OCR found. */
        fun suggestDoc(info: ReceiptInfo?): Doc {
            val receipt = info?.looksLikeReceipt == true
            return Doc(
                id = Library.newId(),
                title = (if (receipt) info?.store else info?.heading ?: info?.store) ?: "Scan",
                type = if (receipt) DocType.RECEIPT else DocType.DOCUMENT,
                date = info?.date?.toString() ?: Library.today(),
                amount = if (receipt) info?.amount else null,
                currency = info?.currency,
            )
        }
    }
}
