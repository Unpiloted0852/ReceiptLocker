package com.example.receiptlocker.scan

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Watches the camera preview and decides when to take a page, the way a person would:
 * wait until a page fills enough of the frame and the phone is steady, take it at the
 * sharpest moment, then wait for the next page. A page that was already taken is skipped.
 *
 * Runs entirely on small grayscale frames (≈480 px long side), so it keeps up with the preview.
 * No camera code here: frames come in, decisions go out, which keeps it testable.
 */
class LiveTracker(
    /** How long the page must stay put before it is taken. */
    private val steadyMs: Long = 450,
    /** Take it anyway after this long, even if the sharpness never peaks clearly. */
    private val patienceMs: Long = 1400,
) {
    enum class State {
        /** No page in view. */
        SEARCHING,
        /** A page is in view but too small to scan well. */
        MOVE_CLOSER,
        /** The page runs off the edge of the picture. */
        FIT_PAGE,
        /** A good page: holding still before taking it. */
        HOLD_STEADY,
        /** Time to take it (reported once per page). */
        CAPTURE,
        /** Taken: waiting for the next page. */
        NEXT_PAGE,
        /** The page in view was already taken earlier. */
        ALREADY_SCANNED,
    }

    class Update(
        val state: State,
        /** Page outline in frame coordinates (smoothed for display), or null. */
        val quad: Quad?,
        /** 0..1: how close the page is to being taken. */
        val progress: Float,
        /** Fingerprint of the page at this moment (set when [state] is CAPTURE). */
        val signature: FloatArray? = null,
    )

    private var smooth: Quad? = null
    private var lastRaw: Quad? = null
    private var steadySince = -1L
    private var bestSharp = 0.0
    private var lastSeen = -1L
    private var prevSmall: Mat? = null
    private var lastFrame = -1L

    /** Fingerprints of pages taken so far in this scan. */
    private val taken = ArrayList<FloatArray>()
    /** Fingerprint of the page just taken: nothing is taken until the view changes from it. */
    private var waitingOn: FloatArray? = null
    private var waitingSince = 0L

    var autoCapture = true

    /** How much the page in view looks like the closest page already taken (for diagnostics). */
    var lastDuplicateScore = 0.0
        private set

    fun reset() {
        taken.clear(); waitingOn = null; smooth = null; lastRaw = null; steadySince = -1; bestSharp = 0.0
        prevSmall?.release(); prevSmall = null
    }

    /** The caller took a page by hand (shutter button): treat it like an automatic capture. */
    fun markTaken(sig: FloatArray?, now: Long) {
        if (sig != null) { taken += sig; waitingOn = sig; waitingSince = now }
        steadySince = -1; bestSharp = 0.0
    }

    /** Forget the last page taken (its capture failed), so it can be taken again. */
    fun undoLast() {
        if (taken.isNotEmpty()) taken.removeAt(taken.lastIndex)
        waitingOn = null
    }

    fun onFrame(gray: Mat, now: Long): Update {
        val w = gray.cols().toDouble(); val h = gray.rows().toDouble()
        val diag = hypot(w, h)
        // Movement is measured per 66 ms (one frame at 15 fps), whatever the camera's frame rate.
        val dt = if (lastFrame < 0) 66L else (now - lastFrame).coerceIn(15L, 500L)
        lastFrame = now
        val perStep = 66.0 / dt
        val shake = cameraShake(gray) * perStep

        val found = PageDetector.detect(gray)?.quad?.takeIf { usable(it, w, h) != Usable.NO }
        if (found == null) {
            // A moment without a page (it is being turned) also counts as a change of page.
            if (lastSeen >= 0 && now - lastSeen > 350) { smooth = null; waitingOn = null }
            lastRaw = null; steadySince = -1; bestSharp = 0.0
            return Update(State.SEARCHING, smooth, 0f)
        }
        lastSeen = now

        // Smooth the outline for display, but follow big moves at once.
        val moved = (lastRaw?.let { found.moveFrom(it, diag) } ?: 1.0) * perStep
        lastRaw = found
        smooth = smooth?.let { s -> if (found.moveFrom(s, diag) > 0.06) found else lerp(s, found, 0.45) } ?: found
        val shown = smooth

        if (usable(found, w, h) == Usable.SMALL) {
            steadySince = -1; bestSharp = 0.0
            return Update(State.MOVE_CLOSER, shown, 0f)
        }
        if (touchesEdge(found, w, h)) {
            steadySince = -1; bestSharp = 0.0
            return Update(State.FIT_PAGE, shown, 0f)
        }

        // Snap onto the page's real edges: the fingerprint needs the outline to within a pixel or two.
        val exact = runCatching { PageDetector.refine(gray, found) }.getOrDefault(found)
        val sig = signature(gray, exact)

        // Just took a page: wait until a different one is in view.
        waitingOn?.let { last ->
            if (similarity(sig, last) > DUPLICATE || now - waitingSince < 500) {
                steadySince = -1; bestSharp = 0.0
                return Update(State.NEXT_PAGE, shown, 1f)
            }
            waitingOn = null
        }
        // A page taken earlier in this scan (flipped back to it).
        lastDuplicateScore = taken.maxOfOrNull { similarity(sig, it) } ?: 0.0
        if (lastDuplicateScore > DUPLICATE) {
            steadySince = -1; bestSharp = 0.0
            return Update(State.ALREADY_SCANNED, shown, 0f)
        }

        val still = moved < 0.005 && shake < 4.0
        if (!still) { steadySince = -1; bestSharp = 0.0; return Update(State.HOLD_STEADY, shown, 0f) }
        if (steadySince < 0) steadySince = now
        val held = now - steadySince
        val sharp = sharpness(gray, exact)
        val wasBest = bestSharp
        bestSharp = max(bestSharp, sharp)
        val progress = (held.toFloat() / steadyMs).coerceIn(0f, 1f)

        // Best frame: once steady, take it when this frame is about as sharp as any seen while
        // holding still (not on a dip caused by a small wobble), or once patience runs out.
        val atPeak = held >= steadyMs && sharp >= 0.92 * wasBest
        if (autoCapture && (atPeak || held >= patienceMs)) {
            taken += sig; waitingOn = sig; waitingSince = now
            steadySince = -1; bestSharp = 0.0
            return Update(State.CAPTURE, shown, 1f, sig)
        }
        return Update(State.HOLD_STEADY, shown, if (autoCapture) progress else 0f)
    }

    /** Fingerprint of the page currently in view, for a capture made by hand. */
    fun signatureNow(gray: Mat): FloatArray? {
        val q = PageDetector.detect(gray)?.quad ?: return null
        return signature(gray, runCatching { PageDetector.refine(gray, q) }.getOrDefault(q))
    }

    // ---------------------------------------------------------------- measures

    private enum class Usable { NO, SMALL, OK }

    private fun usable(q: Quad, w: Double, h: Double): Usable {
        val frac = q.area() / (w * h)
        if (frac < 0.06) return Usable.NO
        if (frac < 0.18) return Usable.SMALL
        return Usable.OK
    }

    /** A corner on (or past) the edge of the picture means part of the page is cut off. */
    private fun touchesEdge(q: Quad, w: Double, h: Double): Boolean {
        val m = 0.012 * max(w, h)
        return q.pts.any { it.x < m || it.y < m || it.x > w - 1 - m || it.y > h - 1 - m }
    }

    /** Average change between this frame and the last, on a tiny copy: high while the phone moves. */
    private fun cameraShake(gray: Mat): Double {
        val small = Mat()
        Imgproc.resize(gray, small, Size(48.0, 64.0), 0.0, 0.0, Imgproc.INTER_AREA)
        val prev = prevSmall
        prevSmall = small
        if (prev == null) return 99.0
        val d = Mat(); Core.absdiff(small, prev, d)
        val v = Core.mean(d).`val`[0]
        d.release(); prev.release()
        return v
    }

    companion object {
        /** Similarity above which two pages count as the same page. */
        const val DUPLICATE = 0.80

        /** The page straightened to a small, fixed size. */
        private fun flat(gray: Mat, q: Quad, w: Int, h: Int): Mat {
            val src = MatOfPoint2f(*q.pts.toTypedArray())
            val dst = MatOfPoint2f(Point(0.0, 0.0), Point(w - 1.0, 0.0), Point(w - 1.0, h - 1.0), Point(0.0, h - 1.0))
            val m = Imgproc.getPerspectiveTransform(src, dst)
            val out = Mat()
            Imgproc.warpPerspective(gray, out, m, Size(w.toDouble(), h.toDouble()), Imgproc.INTER_AREA)
            src.release(); dst.release(); m.release()
            return out
        }

        /**
         * How sharp the page is: the spread of the Laplacian over the straightened page,
         * so the background doesn't count.
         */
        fun sharpness(gray: Mat, q: Quad, w: Int = 240, h: Int = 320): Double {
            val page = flat(gray, q, w, h)
            val lap = Mat(); Imgproc.Laplacian(page, lap, CvType.CV_64F)
            val mean = MatOfDouble(); val sd = MatOfDouble()
            Core.meanStdDev(lap, mean, sd)
            val v = sd.toArray()[0]
            page.release(); lap.release(); mean.release(); sd.release()
            return v * v
        }

        /**
         * A fingerprint of the page's layout: where its text and lines are. It ignores lighting
         * and exactly how the page is framed, so the same page seen twice matches, while two
         * pages of the same form with different text don't.
         */
        fun signature(gray: Mat, q: Quad): FloatArray = signature(gray, q, SIG_W, SIG_H, 3, true)

        const val SIG_W = 60
        const val SIG_H = 80

        fun signature(gray: Mat, q: Quad, gw: Int, gh: Int, upscale: Int = 4, bin: Boolean = false): FloatArray {
            val page = flat(gray, q, gw * upscale, gh * upscale)
            // Remove lighting: keep only what is darker than the paper around it (ink).
            val bg = Mat(); Imgproc.blur(page, bg, Size(15.0, 15.0))
            val ink = Mat(); Core.subtract(bg, page, ink)
            if (bin) Imgproc.threshold(ink, ink, 12.0, 255.0, Imgproc.THRESH_BINARY)
            val small = Mat(); Imgproc.resize(ink, small, Size(gw.toDouble(), gh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            val f = Mat(); small.convertTo(f, CvType.CV_32F)
            val arr = FloatArray(gw * gh); f.get(0, 0, arr)
            page.release(); bg.release(); ink.release(); small.release(); f.release()
            // Zero mean, unit length: similarity is then a plain dot product.
            val mean = arr.average().toFloat()
            var n = 0.0
            for (i in arr.indices) { arr[i] -= mean; n += arr[i] * arr[i] }
            val len = sqrt(n).toFloat().takeIf { it > 1e-3f } ?: return arr
            for (i in arr.indices) arr[i] /= len
            return arr
        }

        /**
         * Similarity of two fingerprints, 1 for the same page. A small shift is allowed for, since
         * the outline is never found in exactly the same place twice.
         */
        fun similarity(a: FloatArray, b: FloatArray): Double = similarity(a, b, SIG_W, SIG_H, 2)

        fun similarity(a: FloatArray, b: FloatArray, gw: Int, gh: Int, shift: Int = 1): Double {
            var best = -1.0
            for (dy in -shift..shift) for (dx in -shift..shift) {
                var s = 0.0
                for (y in 0 until gh) {
                    val yy = y + dy; if (yy !in 0 until gh) continue
                    for (x in 0 until gw) {
                        val xx = x + dx; if (xx !in 0 until gw) continue
                        s += a[y * gw + x] * b[yy * gw + xx]
                    }
                }
                best = max(best, s)
            }
            return best
        }

        private fun lerp(a: Quad, b: Quad, t: Double) =
            Quad(a.pts.indices.map { Point(a.pts[it].x + (b.pts[it].x - a.pts[it].x) * t, a.pts[it].y + (b.pts[it].y - a.pts[it].y) * t) })
    }
}
