package com.example.receiptlocker.scan

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File

enum class PageFilter(val label: String) {
    AUTO("Clean"), COLOR("Color"), GRAY("Gray"), BW("B&W"), ORIGINAL("Original")
}

/** Perspective correction, clean-up filters and JPEG I/O. Mats are RGBA unless noted. */
object PageImage {

    fun warp(src: Mat, quad: Quad, maxLong: Double = 2400.0): Mat {
        val size = quad.outputSize(maxLong)
        val dstPts = MatOfPoint2f(
            Point(0.0, 0.0), Point(size.width - 1, 0.0), Point(size.width - 1, size.height - 1), Point(0.0, size.height - 1),
        )
        val srcPts = MatOfPoint2f(*quad.pts.toTypedArray())
        val m = Imgproc.getPerspectiveTransform(srcPts, dstPts)
        val out = Mat()
        Imgproc.warpPerspective(src, out, m, size, Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE)
        srcPts.release(); dstPts.release(); m.release()
        return out
    }

    /** Returns a new RGBA Mat. */
    fun applyFilter(src: Mat, filter: PageFilter): Mat = when (filter) {
        PageFilter.ORIGINAL -> src.clone()
        PageFilter.COLOR -> clean(src, color = true, black = 18.0, white = 246.0, sharpen = 0.5)
        PageFilter.AUTO -> clean(src, color = true, black = 45.0, white = 228.0, sharpen = 0.8)
        PageFilter.GRAY -> clean(src, color = false, black = 40.0, white = 230.0, sharpen = 0.8)
        PageFilter.BW -> {
            val g = clean(src, color = false, black = 0.0, white = 255.0, sharpen = 0.4)
            val gray = Mat(); Imgproc.cvtColor(g, gray, Imgproc.COLOR_RGBA2GRAY); g.release()
            val block = (minOf(gray.cols(), gray.rows()) / 40).let { if (it % 2 == 0) it + 1 else it }.coerceAtLeast(15)
            Imgproc.adaptiveThreshold(gray, gray, 255.0, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C, Imgproc.THRESH_BINARY, block, 14.0)
            val out = Mat(); Imgproc.cvtColor(gray, out, Imgproc.COLOR_GRAY2RGBA); gray.release()
            out
        }
    }

    /**
     * Scanner-style clean-up:
     *  1. a 3×3 median removes sensor grain and JPEG speckle without blurring letters;
     *  2. the paper's own brightness is estimated everywhere and divided out, which removes
     *     shadows, uneven light and colour casts;
     *  3. an unsharp mask crisps the lettering;
     *  4. a tone curve makes paper pure white ([white] and above) and ink solid ([black] and below).
     */
    private fun clean(src: Mat, color: Boolean, black: Double, white: Double, sharpen: Double): Mat {
        val rgb = Mat(); Imgproc.cvtColor(src, rgb, Imgproc.COLOR_RGBA2RGB)
        Imgproc.medianBlur(rgb, rgb, 3)
        val bg = paperLevel(rgb)
        val out = Mat()
        Core.divide(rgb, bg, out, 255.0)
        rgb.release(); bg.release()
        val work = if (color) out else Mat().also { g -> Imgproc.cvtColor(out, g, Imgproc.COLOR_RGB2GRAY); out.release() }

        if (sharpen > 0) {
            val sigma = maxOf(0.7, maxOf(work.cols(), work.rows()) / 2200.0)
            val soft = Mat(); Imgproc.GaussianBlur(work, soft, Size(), sigma)
            Core.addWeighted(work, 1 + sharpen, soft, -sharpen, 0.0, work)
            soft.release()
        }
        val alpha = 255.0 / (white - black)
        work.convertTo(work, -1, alpha, -black * alpha)

        val rgba = Mat()
        Imgproc.cvtColor(work, rgba, if (color) Imgproc.COLOR_RGB2RGBA else Imgproc.COLOR_GRAY2RGBA)
        work.release()
        return rgba
    }

    /**
     * How bright bare paper would be at every pixel (RGB, same size as [rgb]).
     *
     * Two estimates, on a 1/8-size copy: a "fine" one that closes away lettering with a small
     * window, so it follows shadow edges closely; and a "coarse" one that takes the brightest
     * paper within a sixth of the page, which bridges big logos and colour blocks. Shadows are
     * grey and moderate, so where the fine estimate is darker than the coarse one but still
     * neutral and not too dark it's a shadow: use the fine one. Where it's coloured or very dark
     * it's artwork that must keep its colour: use the coarse one.
     */
    private fun paperLevel(rgb: Mat): Mat {
        val scale = 0.125
        val small = Mat(); Imgproc.resize(rgb, small, Size(), scale, scale, Imgproc.INTER_AREA)
        val sw = small.cols(); val sh = small.rows()
        fun odd(n: Int) = n.coerceAtLeast(3).let { if (it % 2 == 0) it + 1 else it }.toDouble()

        val fine = Mat()
        val kf = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(odd(maxOf(sw, sh) / 40), odd(maxOf(sw, sh) / 40)))
        Imgproc.morphologyEx(small, fine, Imgproc.MORPH_CLOSE, kf)
        Imgproc.medianBlur(fine, fine, 5)
        val coarse = Mat()
        val kc = odd(minOf(sw, sh) / 6)
        Imgproc.dilate(small, coarse, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(kc, kc)))
        Imgproc.GaussianBlur(coarse, coarse, Size(kc, kc), 0.0)
        small.release(); kf.release()

        val n = sw * sh * 3
        val f = ByteArray(n); fine.get(0, 0, f)
        val c = ByteArray(n); coarse.get(0, 0, c)
        val o = ByteArray(n)
        for (i in 0 until n step 3) {
            val fr = f[i].toInt() and 0xFF; val fg = f[i + 1].toInt() and 0xFF; val fb = f[i + 2].toInt() and 0xFF
            val cr = c[i].toInt() and 0xFF; val cg = c[i + 1].toInt() and 0xFF; val cb = c[i + 2].toInt() and 0xFF
            val fl = (fr + fg + fb) / 3.0; val cl = maxOf(1.0, (cr + cg + cb) / 3.0)
            val mx = maxOf(fr, fg, fb); val mn = minOf(fr, fg, fb)
            val sat = if (mx == 0) 0.0 else (mx - mn).toDouble() / mx
            val ratio = fl / cl
            // 1 = shadowed paper (use fine), 0 = artwork (use coarse); soft edges both ways.
            val neutral = ((0.30 - sat) / 0.12).coerceIn(0.0, 1.0)
            val lightEnough = ((ratio - 0.35) / 0.15).coerceIn(0.0, 1.0)
            val wgt = neutral * lightEnough
            o[i] = (fr * wgt + cr * (1 - wgt)).toInt().toByte()
            o[i + 1] = (fg * wgt + cg * (1 - wgt)).toInt().toByte()
            o[i + 2] = (fb * wgt + cb * (1 - wgt)).toInt().toByte()
        }
        fine.release(); coarse.release()
        val est = Mat(sh, sw, CvType.CV_8UC3); est.put(0, 0, o)
        Imgproc.GaussianBlur(est, est, Size(5.0, 5.0), 0.0)
        // Never brighten more than ~2.2×: protects dark areas that aren't shadowed paper.
        Core.max(est, Scalar.all(112.0), est)
        val bg = Mat(); Imgproc.resize(est, bg, rgb.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
        est.release()
        return bg
    }

    fun rotate(src: Mat, degrees: Int): Mat {
        val out = Mat()
        when (((degrees % 360) + 360) % 360) {
            90 -> Core.rotate(src, out, Core.ROTATE_90_CLOCKWISE)
            180 -> Core.rotate(src, out, Core.ROTATE_180)
            270 -> Core.rotate(src, out, Core.ROTATE_90_COUNTERCLOCKWISE)
            else -> src.copyTo(out)
        }
        return out
    }

    fun resizeMaxLong(src: Mat, maxLong: Int): Mat {
        val long = maxOf(src.cols(), src.rows())
        if (long <= maxLong) return src.clone()
        val s = maxLong.toDouble() / long
        val out = Mat(); Imgproc.resize(src, out, Size(), s, s, Imgproc.INTER_AREA)
        return out
    }

    fun encodeJpeg(rgba: Mat, quality: Int = 88): ByteArray {
        val bgr = Mat(); Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
        val buf = MatOfByte()
        Imgcodecs.imencode(".jpg", bgr, buf, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, quality))
        bgr.release()
        return buf.toArray().also { buf.release() }
    }

    fun writeJpeg(rgba: Mat, file: File, quality: Int = 88) = file.writeBytes(encodeJpeg(rgba, quality))

    fun readJpeg(file: File): Mat {
        val bgr = Imgcodecs.imread(file.absolutePath, Imgcodecs.IMREAD_COLOR)
        require(!bgr.empty()) { "unreadable ${file.name}" }
        val rgba = Mat(); Imgproc.cvtColor(bgr, rgba, Imgproc.COLOR_BGR2RGBA); bgr.release()
        return rgba
    }

    fun toBitmap(rgba: Mat): Bitmap {
        val bmp = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(rgba, bmp)
        return bmp
    }

    fun fromBitmap(bmp: Bitmap): Mat {
        val m = Mat(bmp.height, bmp.width, CvType.CV_8UC4)
        Utils.bitmapToMat(if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false), m)
        return m
    }
}
