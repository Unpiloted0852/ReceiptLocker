package com.example.receiptlocker.scan

import android.content.Context
import android.util.Log
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.dnn.Dnn
import org.opencv.dnn.Net
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Finds the page in a picture. A small neural network trained on phone photos of documents
 * and receipts (DocQuadNet, from the open-source MakeACopy scanner) proposes the corners; the
 * classic edge-based [PageDetector] proposes its own; each is snapped onto the paper's real edges,
 * and the outline whose sides best follow strong edges wins. Runs entirely on the phone.
 */
object PageFinder {
    private const val TAG = "PageFinder"
    private const val IN = 256
    private const val OUT = 64

    class Found(val quad: Quad, val confidence: Double, val fromModel: Boolean)

    private var net: Net? = null
    private val lock = Any()

    /** Loads the model once; without it, only the classic detector is used. */
    fun setup(context: Context) = synchronized(lock) {
        if (net != null) return@synchronized
        try {
            val bytes = context.assets.open("docquad/docquadnet256.onnx").use { it.readBytes() }
            net = Dnn.readNetFromONNX(MatOfByte(*bytes))
        } catch (e: Throwable) {
            Log.e(TAG, "model not loaded", e)
        }
    }

    /**
     * [rgb]: 8-bit RGB picture, any size (≈480 px long side is plenty). [gray]: the same picture
     * in gray. Returns null when no page is found with reasonable confidence.
     * [tryRotations]: if the model isn't sure, try it again on tilted copies (slower; for photos).
     */
    fun find(rgb: Mat, gray: Mat, tryRotations: Boolean = false): Found? {
        // Finding the page needs no more than ≈480 px; larger pictures are searched shrunk.
        val long = maxOf(gray.cols(), gray.rows())
        if (long > 520) {
            val k = 480.0 / long
            val r = Mat(); val g = Mat()
            Imgproc.resize(rgb, r, Size(), k, k, Imgproc.INTER_AREA); Imgproc.resize(gray, g, Size(), k, k, Imgproc.INTER_AREA)
            val f = find(r, g, tryRotations)
            r.release(); g.release()
            return f?.let { Found(Quad(it.quad.pts.map { p -> Point(p.x / k, p.y / k) }), it.confidence, it.fromModel) }
        }
        val w = gray.cols(); val h = gray.rows()
        val grad = Gradients(gray)
        val candidates = ArrayList<Pair<Found, Double>>()

        model(rgb, tryRotations)?.let { (q, conf) ->
            if (conf >= 0.2 && reasonable(q, w, h)) {
                val snapped = runCatching { PageDetector.refine(gray, q, 0.03, 35) }.getOrDefault(q)
                val score = grad.edgeScore(snapped) + if (conf >= 0.6) 0.15 else 0.0
                candidates += Found(snapped, conf, true) to score
            }
        }
        PageDetector.detect(gray)?.quad?.let { q ->
            val snapped = runCatching { PageDetector.refine(gray, q) }.getOrDefault(q)
            val score = grad.edgeScore(snapped)
            candidates += Found(snapped, score, false) to score
        }
        grad.release()
        val best = candidates.maxByOrNull { it.second } ?: return null
        val (found, score) = best
        // Trust the model when it is sure; otherwise the outline must sit on real edges. For a single
        // photo ([tryRotations]) a less certain outline still beats none: it can be adjusted in Crop.
        val bar = if (tryRotations) 0.2 else 0.45
        return if ((found.fromModel && found.confidence >= bar) || score >= bar) found else null
    }

    // ------------------------------------------------------------------ model

    /** The model's corners (TL, TR, BR, BL) in [rgb]'s coordinates and its confidence (0..1). */
    private fun model(rgb: Mat, tryRotations: Boolean): Pair<Quad, Double>? {
        var best = runOnce(rgb) ?: return null
        if (!tryRotations || best.second >= 0.5) return best
        // Strongly tilted pages are the model's weak spot: look again at turned copies.
        for (angle in listOf(40.0, -40.0, 90.0)) {
            val center = Point(rgb.cols() / 2.0, rgb.rows() / 2.0)
            val rot = Imgproc.getRotationMatrix2D(center, angle, 1.0)
            val cos = abs(rot.get(0, 0)[0]); val sin = abs(rot.get(0, 1)[0])
            val nw = (rgb.rows() * sin + rgb.cols() * cos).roundToInt(); val nh = (rgb.rows() * cos + rgb.cols() * sin).roundToInt()
            rot.put(0, 2, rot.get(0, 2)[0] + nw / 2.0 - center.x); rot.put(1, 2, rot.get(1, 2)[0] + nh / 2.0 - center.y)
            val turned = Mat(); Imgproc.warpAffine(rgb, turned, rot, Size(nw.toDouble(), nh.toDouble()))
            val r = runOnce(turned); turned.release()
            if (r != null && r.second > best.second) {
                val inv = Mat(); Imgproc.invertAffineTransform(rot, inv)
                val m = DoubleArray(6) { inv.get(it / 3, it % 3)[0] }
                inv.release()
                best = Quad.ordered(r.first.pts.map { p -> Point(m[0] * p.x + m[1] * p.y + m[2], m[3] * p.x + m[4] * p.y + m[5]) }) to r.second
            }
            rot.release()
        }
        return best
    }

    private fun runOnce(rgb: Mat): Pair<Quad, Double>? = synchronized(lock) {
        val n = net ?: return null
        val w = rgb.cols(); val h = rgb.rows()
        val s = min(IN.toDouble() / w, IN.toDouble() / h)
        val nw = (w * s).roundToInt().coerceIn(1, IN); val nh = (h * s).roundToInt().coerceIn(1, IN)
        val ox = (IN - nw) / 2; val oy = (IN - nh) / 2
        // Letterbox onto black, exactly as the model was trained.
        val canvas = Mat(IN, IN, CvType.CV_8UC3, Scalar(0.0, 0.0, 0.0))
        val small = Mat(); Imgproc.resize(rgb, small, Size(nw.toDouble(), nh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        small.copyTo(canvas.submat(Rect(ox, oy, nw, nh))); small.release()
        val blob = Dnn.blobFromImage(canvas, 1 / 255.0, Size(IN.toDouble(), IN.toDouble()), Scalar(0.0, 0.0, 0.0), false, false)
        canvas.release()
        n.setInput(blob)
        val outs = ArrayList<Mat>()
        n.forward(outs, arrayListOf("out0", "out1")) // OpenCV needs a java.util.ArrayList here
        blob.release()
        val heat = FloatArray(4 * OUT * OUT)
        outs[0].reshape(1, 1).get(0, 0, heat)
        outs.forEach { it.release() }

        var conf = 1.0
        val pts = (0 until 4).map { c ->
            val base = c * OUT * OUT
            var bi = 0; var bv = Float.NEGATIVE_INFINITY
            for (i in 0 until OUT * OUT) if (heat[base + i] > bv) { bv = heat[base + i]; bi = i }
            conf = min(conf, sigmoid(bv.toDouble()))
            val iy = bi / OUT; val ix = bi % OUT
            // Sub-cell position: probability-weighted centre of the 3×3 around the peak.
            var sx = 0.0; var sy = 0.0; var sw = 0.0
            for (y in maxOf(iy - 1, 0)..minOf(iy + 1, OUT - 1)) for (x in maxOf(ix - 1, 0)..minOf(ix + 1, OUT - 1)) {
                val p = sigmoid(heat[base + y * OUT + x].toDouble()); sx += p * x; sy += p * y; sw += p
            }
            val fx = if (sw > 0) sx / sw else ix.toDouble(); val fy = if (sw > 0) sy / sw else iy.toDouble()
            Point(((fx + 0.5) * 4 - ox) / s, ((fy + 0.5) * 4 - oy) / s)
        }
        Quad(pts) to conf
    }

    private fun sigmoid(x: Double) = 1 / (1 + exp(-x.coerceIn(-50.0, 50.0)))

    /** A page-like outline: big enough, convex, not folded over itself. */
    private fun reasonable(q: Quad, w: Int, h: Int): Boolean {
        if (q.area() < 0.04 * w * h) return false
        var sign = 0
        for (i in 0 until 4) {
            val a = q.pts[i]; val b = q.pts[(i + 1) % 4]; val c = q.pts[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            val sg = if (cross > 0) 1 else -1
            if (sign == 0) sign = sg else if (sg != sign) return false
        }
        return true
    }

    // ------------------------------------------------------------- edge score

    /** Image gradients, for judging how well an outline follows real edges. */
    private class Gradients(gray: Mat) {
        val w = gray.cols(); val h = gray.rows()
        val gx = ShortArray(w * h); val gy = ShortArray(w * h)
        init {
            val blur = Mat(); Imgproc.GaussianBlur(gray, blur, Size(0.0, 0.0), 1.5)
            val x = Mat(); val y = Mat()
            Imgproc.Sobel(blur, x, CvType.CV_16S, 1, 0); Imgproc.Sobel(blur, y, CvType.CV_16S, 0, 1)
            x.get(0, 0, gx); y.get(0, 0, gy); blur.release(); x.release(); y.release()
        }

        /** Share of points along the weakest side that sit on a clear edge (0..1). */
        fun edgeScore(q: Quad): Double {
            var worst = 1.0
            for (i in 0 until 4) {
                val a = q.pts[i]; val b = q.pts[(i + 1) % 4]
                val len = hypot(b.x - a.x, b.y - a.y).takeIf { it > 1 } ?: return 0.0
                val nx = -(b.y - a.y) / len; val ny = (b.x - a.x) / len
                var on = 0; val n = 30
                for (k in 0 until n) {
                    val t = 0.08 + 0.84 * k / (n - 1)
                    val x = (a.x + (b.x - a.x) * t).toInt(); val y = (a.y + (b.y - a.y) * t).toInt()
                    if (x !in 0 until w || y !in 0 until h) continue
                    val j = y * w + x
                    if (abs(gx[j] * nx + gy[j] * ny) > 30) on++
                }
                worst = min(worst, on.toDouble() / n)
            }
            return worst
        }

        fun release() {}
    }

}
