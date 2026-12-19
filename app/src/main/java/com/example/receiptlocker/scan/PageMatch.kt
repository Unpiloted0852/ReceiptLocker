package com.example.receiptlocker.scan

import org.opencv.core.DMatch
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.features2d.DescriptorMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot

/**
 * Tells whether two views show the same page. Each page is straightened, small details of its
 * text are found and described, and two views count as the same page when those details match
 * *in the same places* over most of the page. Requiring matches all over the page (not just a
 * few) keeps pages that share a printed header (receipts from one shop, pages of one form)
 * apart, while lighting, blur, distance and angle barely matter.
 */
object PageMatch {
    private const val W = 360
    private const val H = 480
    private const val COLS = 4
    private const val ROWS = 6

    /** Score (0..100) from which two views are the same page. */
    const val SAME = 40
    /** Score below which the view has clearly moved on to a different page. */
    const val DIFFERENT = 25

    class Features internal constructor(internal val pts: FloatArray, internal val des: Mat, internal val cells: IntArray) {
        fun release() = des.release()
    }

    private val orb: ORB by lazy { ORB.create(800, 1.3f, 4, 15, 0, 2, ORB.HARRIS_SCORE, 15, 10) }
    private val matcher: DescriptorMatcher by lazy { DescriptorMatcher.create(DescriptorMatcher.BRUTEFORCE_HAMMING) }
    private val clahe by lazy { Imgproc.createCLAHE(2.0, Size(4.0, 4.0)) }

    /** Details of the page outlined by [q] in [gray]; null if the page has almost none (blank). */
    fun features(gray: Mat, q: Quad): Features? = synchronized(this) {
        val src = MatOfPoint2f(*q.pts.toTypedArray())
        val dst = MatOfPoint2f(Point(0.0, 0.0), Point(W - 1.0, 0.0), Point(W - 1.0, H - 1.0), Point(0.0, H - 1.0))
        val m = Imgproc.getPerspectiveTransform(src, dst)
        val page = Mat()
        Imgproc.warpPerspective(gray, page, m, Size(W.toDouble(), H.toDouble()), Imgproc.INTER_AREA)
        src.release(); dst.release(); m.release()
        clahe.apply(page, page)
        val kp = MatOfKeyPoint(); val des = Mat()
        orb.detectAndCompute(page, Mat(), kp, des)
        page.release()
        val keys = kp.toArray(); kp.release()
        if (keys.size < 8 || des.empty()) { des.release(); return null }
        val pts = FloatArray(keys.size * 2)
        val cells = IntArray(COLS * ROWS)
        keys.forEachIndexed { i, k -> pts[2 * i] = k.pt.x.toFloat(); pts[2 * i + 1] = k.pt.y.toFloat(); cells[cell(k.pt.x, k.pt.y)]++ }
        Features(pts, des, cells)
    }

    private fun cell(x: Double, y: Double): Int {
        val cx = (x / (W.toDouble() / COLS)).toInt().coerceIn(0, COLS - 1)
        val cy = (y / (H.toDouble() / ROWS)).toInt().coerceIn(0, ROWS - 1)
        return cy * COLS + cx
    }

    /** How much of the page matches (0..100): the share of its textured areas with details in the same place. */
    fun score(a: Features, b: Features): Int = synchronized(this) {
        val knn = ArrayList<MatOfDMatch>()
        matcher.knnMatch(a.des, b.des, knn, 2)
        val good = ArrayList<DMatch>()
        for (mm in knn) {
            val two = mm.toArray(); mm.release()
            if (two.size == 2 && two[0].distance < 0.8f * two[1].distance) good += two[0]
        }
        if (good.size < 8) return 0
        // Both views are straightened to the same rectangle, so the same detail sits in the same
        // place, up to a small overall offset from slightly different outlines.
        val dx = good.map { b.pts[2 * it.trainIdx] - a.pts[2 * it.queryIdx] }.sorted()
        val dy = good.map { b.pts[2 * it.trainIdx + 1] - a.pts[2 * it.queryIdx + 1] }.sorted()
        val ox = dx[dx.size / 2]; val oy = dy[dy.size / 2]
        if (hypot(ox.toDouble(), oy.toDouble()) > 0.08 * W) return 0
        val tol = 0.025 * W
        val hits = IntArray(COLS * ROWS)
        for (g in good) {
            val ax = a.pts[2 * g.queryIdx]; val ay = a.pts[2 * g.queryIdx + 1]
            val ex = b.pts[2 * g.trainIdx] - ax - ox; val ey = b.pts[2 * g.trainIdx + 1] - ay - oy
            if (hypot(ex.toDouble(), ey.toDouble()) < tol) hits[cell(ax.toDouble(), ay.toDouble())]++
        }
        var textured = 0; var matched = 0
        for (c in hits.indices) if (a.cells[c] >= 4 && b.cells[c] >= 4) { textured++; if (hits[c] >= 2) matched++ }
        if (textured == 0) 0 else Math.round(100f * matched / textured)
    }
}
