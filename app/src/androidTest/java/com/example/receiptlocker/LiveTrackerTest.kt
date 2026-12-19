package com.example.receiptlocker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.receiptlocker.scan.LiveTracker
import com.example.receiptlocker.scan.LiveTracker.State
import com.example.receiptlocker.scan.PageImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.random.Random

/**
 * Simulated camera footage for the live scanner: pages are lined up, held (with hand shake and
 * the odd blurry frame), turned, sometimes shown twice. The tracker must take each new page
 * exactly once, from a sharp frame, and never take a page twice.
 */
@RunWith(AndroidJUnit4::class)
class LiveTrackerTest {
    companion object {
        @BeforeClass @JvmStatic fun init() {
            OpenCVLoader.initLocal()
            com.example.receiptlocker.scan.PageFinder.setup(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext)
        }
        const val W = 360; const val H = 480; const val FRAME_MS = 66L // ≈15 analysed frames a second
    }

    private val words = "total invoice date amount paid tax item qty price store card thank you order ref net sum due cash change receipt bread milk coffee screws paint".split(" ")

    /** A page of a form: the same header and table lines on every page, different text. */

    private fun page(seed: Int, sameForm: Boolean = true): Mat {
        val r = Random(seed)
        val bmp = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(android.graphics.Color.rgb(246, 244, 238))
        val ink = Paint().apply { color = android.graphics.Color.rgb(30, 30, 35); isAntiAlias = true; textSize = 22f }
        val line = Paint().apply { color = android.graphics.Color.rgb(90, 90, 100); strokeWidth = 2f }
        val form = if (sameForm) Random(1) else r
        c.drawRect(40f, 40f, 560f, 120f, line.apply { style = Paint.Style.STROKE })
        ink.textSize = 34f; c.drawText(if (sameForm) "ACME SUPPLY CO" else words.shuffled(form).take(2).joinToString(" ").uppercase(), 60f, 95f, ink)
        ink.textSize = 22f
        var y = 170f
        for (row in 0 until 22) {
            if (sameForm && row % 4 == 0) c.drawLine(40f, y + 8, 560f, y + 8, line)
            val n = 2 + r.nextInt(4)
            val x0 = 50f + r.nextInt(3) * 20
            c.drawText((0 until n).joinToString(" ") { words[r.nextInt(words.size)] }, x0, y, ink)
            c.drawText("%d.%02d".format(r.nextInt(200), r.nextInt(100)), 470f, y, ink)
            y += 28f
        }
        return PageImage.fromBitmap(bmp).also { bmp.recycle() }
    }

    private val table: Mat by lazy {
        // Wood-ish background: noise stretched into streaks.
        val m = Mat(H, W, CvType.CV_8UC1); Core.randu(m, 70.0, 140.0)
        Imgproc.resize(m, m, Size(W / 12.0, H.toDouble())); Imgproc.resize(m, m, Size(W.toDouble(), H.toDouble()))
        m
    }

    /** One camera frame: the page placed in perspective on the table, moved by [dx], [dy]. */
    private fun frame(pageRgba: Mat?, dx: Double, dy: Double, scale: Double = 1.0, blur: Int = 0, hand: Boolean = false): Mat {
        val out = table.clone()
        if (pageRgba != null) {
            val g = Mat(); Imgproc.cvtColor(pageRgba, g, Imgproc.COLOR_RGBA2GRAY)
            val cx = W / 2.0 + dx; val cy = H / 2.0 + dy
            val hw = 135 * scale; val hh = 180 * scale
            val dst = MatOfPoint2f(Point(cx - hw + 8, cy - hh), Point(cx + hw - 4, cy - hh + 10), Point(cx + hw + 6, cy + hh), Point(cx - hw - 6, cy + hh - 6))
            val src = MatOfPoint2f(Point(0.0, 0.0), Point(599.0, 0.0), Point(599.0, 799.0), Point(0.0, 799.0))
            val m = Imgproc.getPerspectiveTransform(src, dst)
            val warped = Mat(); Imgproc.warpPerspective(g, warped, m, Size(W.toDouble(), H.toDouble()))
            val mask = Mat(); Imgproc.warpPerspective(Mat(800, 600, CvType.CV_8UC1, Scalar(255.0)), mask, m, Size(W.toDouble(), H.toDouble()))
            warped.copyTo(out, mask)
            g.release(); warped.release(); mask.release(); m.release()
        }
        if (hand) Imgproc.rectangle(out, Point(0.0, 300.0), Point(250.0, 480.0), Scalar(150.0), -1) // a hand turning the page
        if (blur > 0) Imgproc.GaussianBlur(out, out, Size(0.0, 0.0), blur.toDouble())
        Core.add(out, Mat(H, W, CvType.CV_8UC1).also { Core.randn(it, 0.0, 3.0) }, out)
        return out
    }

    private class Shot(val page: Int, val blurred: Boolean)
    private class Run(val captures: MutableList<Shot> = ArrayList(), val states: MutableList<State> = ArrayList())

    /** Plays a scripted sequence of (page index or -1 for none, frames, blur, shaky, hand). */
    private fun play(pages: List<Mat>, script: List<IntArray>): Run {
        val t = LiveTracker()
        val run = Run()
        var now = 0L
        val rnd = Random(7)
        for (step in script) {
            val (p, frames, blur, shaky) = step
            val hand = step.size > 4 && step[4] == 1
            repeat(frames) { i ->
                // Lining up: the first frames of a page slide in; then a little hand tremor.
                val approach = if (shaky == 2) (frames - i) * 6.0 else 0.0
                val jitter = if (shaky == 1) 6.0 else 0.6
                val f = frame(
                    pages.getOrNull(p), approach + rnd.nextDouble(-jitter, jitter), rnd.nextDouble(-jitter, jitter),
                    blur = if (blur == 2 && i % 3 == 1) 3 else blur, hand = hand,
                )
                val u = t.onFrame(f, now)
                run.states += u.state
                if (u.state == State.CAPTURE) {
                    run.captures += Shot(p, blur == 1 || (blur == 2 && i % 3 == 1))
                    val q = u.quad!!.pts.joinToString(" ") { "%.0f,%.0f".format(it.x, it.y) }
                    Log.i("LiveTrackerTest", "capture page $p at step ${script.indexOf(step)} frame $i quad $q")
                }
                f.release(); now += FRAME_MS
            }
        }
        return run
    }

    @Test
    fun takesEachPageOnceFromASharpFrame() {
        val pages = (0 until 4).map { page(100 + it) }
        val run = play(pages, listOf(
            intArrayOf(0, 8, 0, 2),          // slide page 0 into view
            intArrayOf(0, 30, 2, 0),         // hold it; every third frame blurry
            intArrayOf(-1, 8, 0, 0, 1),      // turn the page: hand over the table, no page
            intArrayOf(1, 30, 0, 0),         // page 1
            intArrayOf(2, 30, 0, 0),         // page 2 slid straight on top (no gap)
            intArrayOf(0, 30, 0, 0),         // page 0 again: already scanned
            intArrayOf(3, 6, 0, 1),          // page 3, shaky at first...
            intArrayOf(3, 30, 0, 0),         // ...then held
        ))
        Log.i("LiveTrackerTest", "captures: " + run.captures.joinToString { "${it.page}${if (it.blurred) "(blurry)" else ""}" })
        assertEquals(listOf(0, 1, 2, 3), run.captures.map { it.page })
        assertTrue("a blurry frame was taken", run.captures.none { it.blurred })
        assertTrue("page 0 shown again should be flagged", State.ALREADY_SCANNED in run.states)
    }

    @Test
    fun doesNotTakeWhileMovingOrFromFar() {
        val pages = listOf(page(7))
        val run = play(pages, listOf(intArrayOf(0, 40, 0, 1)))  // shaking the whole time
        assertEquals(0, run.captures.size)
        val t = LiveTracker()
        var now = 0L
        repeat(30) { val f = frame(pages[0], 0.0, 0.0, scale = 0.35); val u = t.onFrame(f, now); f.release(); now += FRAME_MS
            assertTrue(u.state != State.CAPTURE) }
    }

    @Test
    fun pagesOfTheSameFormAreNotDuplicates() {
        val t0 = 0
        val sims = ArrayList<Double>()
        for (a in 0 until 6) for (b in a + 1 until 6) {
            val fa = frame(page(200 + a), 0.0, 0.0); val fb = frame(page(200 + b), 3.0, -2.0)
            val qa = com.example.receiptlocker.scan.PageDetector.detect(fa)!!.quad
            val qb = com.example.receiptlocker.scan.PageDetector.detect(fb)!!.quad
            sims += LiveTracker.similarity(LiveTracker.signature(fa, qa), LiveTracker.signature(fb, qb))
            fa.release(); fb.release()
        }
        val same = ArrayList<Double>()
        for (a in 0 until 6) {
            val p = page(200 + a)
            val fa = frame(p, 0.0, 0.0); val fb = frame(p, 9.0, 7.0, scale = 0.92)
            val qa = com.example.receiptlocker.scan.PageDetector.detect(fa)!!.quad
            val qb = com.example.receiptlocker.scan.PageDetector.detect(fb)!!.quad
            same += LiveTracker.similarity(LiveTracker.signature(fa, qa), LiveTracker.signature(fb, qb))
            fa.release(); fb.release()
        }
        Log.i("LiveTrackerTest", "different pages max %.3f, same page min %.3f".format(sims.max(), same.min()))
        assertTrue("different pages look the same: ${sims.max()}", sims.max() < LiveTracker.DUPLICATE)
        assertTrue("same page not recognised: ${same.min()}", same.min() > LiveTracker.DUPLICATE)
        assertEquals(0, t0)
    }

    @Test
    fun repeatsAreRecognisedFromAnotherDistanceAndBlur() {
        val PM = com.example.receiptlocker.scan.PageMatch
        fun feats(f: Mat) = PM.features(f, com.example.receiptlocker.scan.PageDetector.detect(f)!!.quad)!!
        val diff = ArrayList<Int>()
        for (a in 0 until 6) for (b in a + 1 until 6) {
            val fa = frame(page(300 + a), 0.0, 0.0); val fb = frame(page(300 + b), 6.0, -4.0, scale = 0.9)
            diff += PM.score(feats(fa), feats(fb)); fa.release(); fb.release()
        }
        val same = ArrayList<Int>()
        for (a in 0 until 6) {
            val p = page(300 + a)
            val fa = frame(p, 0.0, 0.0); val fb = frame(p, 14.0, 10.0, scale = 0.8, blur = 1)
            same += PM.score(feats(fa), feats(fb)); fa.release(); fb.release()
        }
        Log.i("LiveTrackerTest", "page match: different pages $diff, same page $same")
        assertTrue("different pages of one form match: ${diff.max()}", diff.max() < PM.SAME)
        assertTrue("same page not recognised: ${same.min()}", same.min() >= PM.SAME)
    }
}
