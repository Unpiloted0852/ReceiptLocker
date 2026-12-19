package com.example.receiptlocker

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.receiptlocker.scan.PageDetector
import com.example.receiptlocker.scan.PageFinder
import com.example.receiptlocker.scan.PageImage
import com.example.receiptlocker.scan.Quad
import org.json.JSONArray
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import kotlin.math.hypot

/**
 * Developer evaluation: labelled photos copied to <files>/eval (with truth.json) are run
 * through the page finder and the classic detector; corner errors are logged.
 */
@RunWith(AndroidJUnit4::class)
class PageFinderEval {
    @Test
    fun evaluate() {
        OpenCVLoader.initLocal()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        PageFinder.setup(ctx)
        val dir = File(ctx.filesDir, "eval")
        val truth = JSONArray(File(dir, "truth.json").readText())
        var okNew = 0; var okOld = 0; var liveMs = 0L; var photoMs = 0L
        for (i in 0 until truth.length()) {
            val c = truth.getJSONObject(i)
            val bmp = BitmapFactory.decodeFile(File(dir, c.getString("file")).path)
            val rgba = PageImage.fromBitmap(bmp); bmp.recycle()
            val k = 480.0 / maxOf(rgba.cols(), rgba.rows())
            val small = Mat(); Imgproc.resize(rgba, small, Size(), k, k, Imgproc.INTER_AREA)
            val rgb = Mat(); Imgproc.cvtColor(small, rgb, Imgproc.COLOR_RGBA2RGB)
            val gray = Mat(); Imgproc.cvtColor(small, gray, Imgproc.COLOR_RGBA2GRAY)
            val tc = c.getJSONArray("corners")
            val t = (0 until 4).map { Point(tc.getJSONArray(it).getDouble(0) * k, tc.getJSONArray(it).getDouble(1) * k) }
            val diag = hypot(gray.cols().toDouble(), gray.rows().toDouble())
            var t0 = System.nanoTime()
            PageFinder.find(rgb, gray, tryRotations = false)
            liveMs += (System.nanoTime() - t0) / 1_000_000
            t0 = System.nanoTime()
            val found = PageFinder.find(rgb, gray, tryRotations = true)
            photoMs += (System.nanoTime() - t0) / 1_000_000
            val eNew = err(found?.quad, t, diag); val eOld = err(PageDetector.detect(gray)?.quad, t, diag)
            if (eNew < 0.03) okNew++; if (eOld < 0.03) okOld++
            Log.i("PageFinderEval", "%-30s new %5.1f%% %s   old %s".format(c.getString("file"), eNew * 100,
                if (found?.fromModel == true) "model" else "classic", if (eOld > 1) "fail" else "%5.1f%%".format(eOld * 100)))
            listOf(rgba, small, rgb, gray).forEach { it.release() }
        }
        val n = truth.length()
        Log.i("PageFinderEval", "within 3%%: new %d/%d, old %d/%d; %d ms live, %d ms per photo".format(okNew, n, okOld, n, liveMs / n, photoMs / n))
    }

    private fun err(q: Quad?, t: List<Point>, diag: Double): Double {
        if (q == null) return 9.9
        var best = 9.9
        for (r in 0 until 4) for (rev in listOf(false, true)) {
            val p = if (rev) q.pts.reversed() else q.pts
            val e = (0 until 4).maxOf { i -> val a = p[(i + r) % 4]; hypot(a.x - t[i].x, a.y - t[i].y) } / diag
            best = minOf(best, e)
        }
        return best
    }
}
