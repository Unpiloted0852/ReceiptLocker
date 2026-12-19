package com.example.receiptlocker.scan

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** Four corners, clockwise from top-left, in some image's pixel space. */
data class Quad(val pts: List<Point>) {
    val tl get() = pts[0]; val tr get() = pts[1]; val br get() = pts[2]; val bl get() = pts[3]

    fun scaled(s: Double) = Quad(pts.map { Point(it.x * s, it.y * s) })

    fun area(): Double {
        var a = 0.0
        for (i in 0 until 4) { val p = pts[i]; val q = pts[(i + 1) % 4]; a += p.x * q.y - q.x * p.y }
        return abs(a) / 2
    }

    /** Output size that keeps the page's real proportions. */
    fun outputSize(maxLong: Double = Double.MAX_VALUE): Size {
        val w = max(dist(tl, tr), dist(bl, br))
        val h = max(dist(tl, bl), dist(tr, br))
        val s = minOf(1.0, maxLong / max(w, h))
        return Size(max(1.0, w * s), max(1.0, h * s))
    }

    /** Largest corner movement relative to [other], as a fraction of [diag]. */
    fun moveFrom(other: Quad, diag: Double) = pts.indices.maxOf { dist(pts[it], other.pts[it]) } / diag

    /** Pulls each corner toward the centre by [f] of the way: trims the sliver of table at the edges. */
    fun inset(f: Double): Quad {
        val cx = pts.sumOf { it.x } / 4; val cy = pts.sumOf { it.y } / 4
        return Quad(pts.map { Point(it.x + (cx - it.x) * f, it.y + (cy - it.y) * f) })
    }

    fun toFloats(): FloatArray = FloatArray(8) { i -> (if (i % 2 == 0) pts[i / 2].x else pts[i / 2].y).toFloat() }

    companion object {
        fun dist(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
        fun full(w: Double, h: Double) = Quad(listOf(Point(0.0, 0.0), Point(w, 0.0), Point(w, h), Point(0.0, h)))
        fun fromFloats(f: FloatArray) = Quad((0 until 4).map { Point(f[it * 2].toDouble(), f[it * 2 + 1].toDouble()) })

        /**
         * Orders any four points clockwise starting top-left (TL, TR, BR, BL). Going round the
         * centre works at any tilt, including pages turned about 45°.
         */
        fun ordered(p: List<Point>): Quad {
            val cx = p.sumOf { it.x } / p.size; val cy = p.sumOf { it.y } / p.size
            val round = p.sortedBy { kotlin.math.atan2(it.y - cy, it.x - cx) } // clockwise on screen (y down)
            val start = round.indices.minBy { round[it].x + round[it].y }
            return Quad(List(4) { round[(start + it) % 4] })
        }
    }
}

/**
 * Finds the sheet of paper in a frame. Two independent passes (edges, and bright-paper
 * blobs) each propose quadrilaterals; the most page-like one wins. Taking the convex hull
 * before simplifying means a thumb over the page's edge doesn't break the outline.
 */
object PageDetector {

    class Result(val quad: Quad, val score: Double)

    /** [gray] should be small (≈480 px long side). */
    fun detect(gray: Mat): Result? {
        val imgArea = gray.rows().toDouble() * gray.cols()
        val blur = Mat()
        Imgproc.GaussianBlur(gray, blur, Size(5.0, 5.0), 0.0)
        var best: Result? = null
        fun consider(r: Result?) { if (r != null && r.score > (best?.score ?: 0.0)) best = r }

        // Pass 1: edges.
        val med = median(blur)
        val edges = Mat()
        Imgproc.Canny(blur, edges, max(10.0, 0.66 * med), max(30.0, 1.33 * med))
        val k3 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        Imgproc.dilate(edges, edges, k3)
        consider(bestQuad(edges, imgArea, gray.cols(), gray.rows()))

        // Pass 2: paper is usually the brightest large thing in view.
        val bin = Mat()
        Imgproc.threshold(blur, bin, 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)
        val k9 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
        Imgproc.morphologyEx(bin, bin, Imgproc.MORPH_CLOSE, k9)
        consider(bestQuad(bin, imgArea, gray.cols(), gray.rows())?.let { Result(it.quad, it.score * 0.95) })

        blur.release(); edges.release(); bin.release(); k3.release(); k9.release()
        return best
    }

    private fun bestQuad(binary: Mat, imgArea: Double, w: Int, h: Int): Result? {
        val contours = ArrayList<MatOfPoint>()
        val hier = Mat()
        Imgproc.findContours(binary, contours, hier, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
        hier.release()
        var best: Result? = null
        for (c in contours.sortedByDescending { Imgproc.contourArea(it) }.take(6)) {
            val area = Imgproc.contourArea(c)
            if (area < imgArea * 0.10) break
            val quad = toQuad(c) ?: continue
            val frac = quad.area() / imgArea
            if (frac < 0.10 || frac > 0.985) continue
            // Reject the frame border itself (Otsu blob of a page that fills the view).
            val onBorder = quad.pts.count { it.x < 3 || it.y < 3 || it.x > w - 4 || it.y > h - 4 }
            if (onBorder >= 3) continue
            val cos = maxCosine(quad)
            if (cos > 0.45) continue
            // How much of the hull the contour actually fills: low means it's not one solid sheet.
            val solidity = area / quad.area()
            if (solidity < 0.80) continue
            val score = frac * (1 - cos) * solidity
            if (score > (best?.score ?: 0.0)) best = Result(quad, score)
        }
        contours.forEach { it.release() }
        return best
    }

    private fun toQuad(c: MatOfPoint): Quad? {
        val hullIdx = MatOfInt()
        Imgproc.convexHull(c, hullIdx)
        val all = c.toArray()
        val hull = MatOfPoint2f(*hullIdx.toArray().map { all[it] }.toTypedArray())
        hullIdx.release()
        val peri = Imgproc.arcLength(hull, true)
        val approx = MatOfPoint2f()
        try {
            for (eps in doubleArrayOf(0.02, 0.03, 0.045, 0.06)) {
                Imgproc.approxPolyDP(hull, approx, eps * peri, true)
                val pts = approx.toArray()
                if (pts.size == 4) return Quad.ordered(pts.toList())
                if (pts.size < 4) break
            }
            // Rounded or clipped corners: fall back to the tightest rotated rectangle.
            val rect = Imgproc.minAreaRect(hull)
            if (Imgproc.contourArea(hull) / rect.size.area() > 0.92) {
                val p = arrayOfNulls<Point>(4); rect.points(p)
                return Quad.ordered(p.filterNotNull())
            }
            return null
        } finally {
            hull.release(); approx.release()
        }
    }

    private fun maxCosine(q: Quad): Double = (0 until 4).maxOf { i ->
        val p0 = q.pts[(i + 3) % 4]; val p1 = q.pts[i]; val p2 = q.pts[(i + 1) % 4]
        val dx1 = p0.x - p1.x; val dy1 = p0.y - p1.y; val dx2 = p2.x - p1.x; val dy2 = p2.y - p1.y
        abs((dx1 * dx2 + dy1 * dy2) / sqrt((dx1 * dx1 + dy1 * dy1) * (dx2 * dx2 + dy2 * dy2) + 1e-10))
    }

    /**
     * Snaps a rough quad (found on a small image) onto the paper's real edges in [gray], a
     * large copy of the same picture in the same coordinates. Each side is searched across its
     * width for the strongest brightness step, a line is fitted through those points (ignoring
     * stray ones: a thumb, a bit of text) and the corners are where the lines meet. Sides that
     * can't be found confidently stay where they were.
     */
    fun refine(gray: Mat, q: Quad, reachFrac: Double = 0.015, minStep: Int = 70): Quad {
        val w = gray.cols(); val h = gray.rows()
        val blur = Mat(); Imgproc.GaussianBlur(gray, blur, Size(5.0, 5.0), 0.0)
        val gx = Mat(); val gy = Mat()
        Imgproc.Sobel(blur, gx, CvType.CV_16S, 1, 0); Imgproc.Sobel(blur, gy, CvType.CV_16S, 0, 1)
        blur.release()
        val ax = ShortArray(w * h); gx.get(0, 0, ax); gx.release()
        val ay = ShortArray(w * h); gy.get(0, 0, ay); gy.release()

        val reach = hypot(w.toDouble(), h.toDouble()) * reachFrac
        val cx = q.pts.sumOf { it.x } / 4; val cy = q.pts.sumOf { it.y } / 4
        // Each side as a line: point + unit direction.
        val lines = (0 until 4).map { i ->
            val a = q.pts[i]; val b = q.pts[(i + 1) % 4]
            val len = Quad.dist(a, b)
            val dx = (b.x - a.x) / len; val dy = (b.y - a.y) / len
            var nx = -dy; var ny = dx
            val mx = (a.x + b.x) / 2; val my = (a.y + b.y) / 2
            if ((mx - cx) * nx + (my - cy) * ny < 0) { nx = -nx; ny = -ny } // normal points outward
            val hits = ArrayList<Point>()
            val samples = 48
            for (k in 0 until samples) {
                val t = 0.08 + 0.84 * k / (samples - 1)
                val px = a.x + (b.x - a.x) * t; val py = a.y + (b.y - a.y) * t
                var bestG = 0.0; var bestS = 0.0
                var s = -reach
                while (s <= reach) {
                    val x = (px + nx * s).toInt(); val y = (py + ny * s).toInt()
                    if (x in 1 until w - 1 && y in 1 until h - 1) {
                        val j = y * w + x
                        // Paper is brighter than what's around it: brightness falls going outward.
                        val g = -(ax[j] * nx + ay[j] * ny)
                        if (g > bestG) { bestG = g; bestS = s }
                    }
                    s += 1.0
                }
                if (bestG > minStep) hits += Point(px + nx * bestS, py + ny * bestS)
            }
            if (hits.size < samples / 3) return@map Pair(a, Point(dx, dy))
            val mat = MatOfPoint2f(*hits.toTypedArray())
            val line = Mat()
            Imgproc.fitLine(mat, line, Imgproc.DIST_HUBER, 0.0, 0.01, 0.01)
            val vf = FloatArray(4); line.get(0, 0, vf); val v = DoubleArray(4) { vf[it].toDouble() }
            mat.release(); line.release()
            // Must stay roughly parallel to the rough side.
            if (abs(v[0] * dy - v[1] * dx) > 0.07) Pair(a, Point(dx, dy))
            else Pair(Point(v[2], v[3]), Point(v[0], v[1]))
        }
        val corners = (0 until 4).map { i -> intersect(lines[(i + 3) % 4], lines[i]) ?: return q }
        if (corners.indices.any { Quad.dist(corners[it], q.pts[it]) > reach * 1.6 }) return q
        return Quad(corners)
    }

    private fun intersect(l1: Pair<Point, Point>, l2: Pair<Point, Point>): Point? {
        val (p, r) = l1; val (s, d) = l2
        val den = r.x * d.y - r.y * d.x
        if (abs(den) < 1e-6) return null
        val t = ((s.x - p.x) * d.y - (s.y - p.y) * d.x) / den
        return Point(p.x + r.x * t, p.y + r.y * t)
    }

    fun median(gray: Mat): Double {
        val hist = IntArray(256)
        val data = ByteArray((gray.total() * gray.channels()).toInt())
        val m = if (gray.isContinuous) gray else gray.clone()
        m.get(0, 0, data)
        if (m !== gray) m.release()
        for (b in data) hist[b.toInt() and 0xFF]++
        var acc = 0; val half = data.size / 2
        for (i in 0 until 256) { acc += hist[i]; if (acc >= half) return i.toDouble() }
        return 128.0
    }

    /** Is this whole frame plausibly a page (paper filling the view, edges out of sight)? */
    fun looksLikeFullFramePage(gray: Mat): Boolean {
        val mean = Core.mean(gray).`val`[0]
        if (mean < 150) return false
        val bright = Mat()
        Imgproc.threshold(gray, bright, 150.0, 255.0, Imgproc.THRESH_BINARY)
        val frac = Core.countNonZero(bright).toDouble() / gray.total()
        bright.release()
        return frac > 0.6
    }

    @Suppress("unused")
    private fun type(m: Mat) = CvType.typeToString(m.type())
}
