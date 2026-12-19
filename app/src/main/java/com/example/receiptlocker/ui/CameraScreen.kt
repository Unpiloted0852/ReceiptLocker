package com.example.receiptlocker.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.outlined.CenterFocusWeak
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.LibraryAddCheck
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import com.example.receiptlocker.scan.LiveTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.receiptlocker.AppModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

@Composable
fun CameraScreen(model: AppModel) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) LiveScanner(model)
        else Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Camera access is needed to scan.", color = Color.White, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Button({ ask.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            TextButton({ model.back() }) { Text("Not now", color = Color.White) }
        }
    }
}

/**
 * The live scanner: the page is outlined as soon as it's in view, taken automatically at the
 * sharpest moment once the phone is steady, and pages already taken are skipped. Everything
 * runs on the phone, inside the app.
 */
@Composable
private fun LiveScanner(model: AppModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val pages by model.session.pages.collectAsState()
    val busy by model.capturesInProgress.collectAsState()
    val prefs = remember { context.getSharedPreferences("scanner", android.content.Context.MODE_PRIVATE) }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var capture by remember { mutableStateOf<ImageCapture?>(null) }
    var torch by remember { mutableStateOf(false) }
    var shooting by remember { mutableStateOf(false) }
    var auto by remember { mutableStateOf(prefs.getBoolean("auto", true)) }
    var live by remember { mutableStateOf(LiveView()) }
    val flash = remember { Animatable(0f) }
    val pulse = remember { Animatable(1f) }

    val tracker = remember { LiveTracker() }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val autoFlag = remember { AtomicBoolean(auto) }
    val busyFlag = remember { AtomicBoolean(false) }
    val markManual = remember { AtomicBoolean(false) }
    val undo = remember { AtomicBoolean(false) }
    val main = remember { Handler(Looper.getMainLooper()) }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    /** Takes one full-resolution picture; [done] gets the file, or null if it failed. */
    fun take(ic: ImageCapture, done: (File?) -> Unit) {
        val dir = File(context.cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "page-${System.nanoTime()}.jpg")
        ic.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) = done(file)
                override fun onError(e: ImageCaptureException) { Log.e("Camera", "capture", e); file.delete(); done(null) }
            },
        )
    }

    /**
     * Takes the page. With an outline, two pictures are taken back to back and the sharper one is
     * kept (if both show the same page), which catches the odd shot blurred by a small wobble.
     */
    fun shoot(hint: FloatArray?, manual: Boolean) {
        val ic = capture ?: return
        if (shooting) return
        shooting = true; busyFlag.set(true)
        if (manual) markManual.set(true)
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        scope.launch { flash.snapTo(1f); flash.animateTo(0f, tween(450)) }
        fun finish(file: File?) {
            shooting = false; busyFlag.set(false)
            if (file == null) { undo.set(true); model.toast("Couldn't take the picture"); return }
            scope.launch { pulse.snapTo(1.25f); pulse.animateTo(1f, tween(300)) }
            model.addCapture(file, hint)
        }
        take(ic) { first ->
            if (first == null || hint == null) return@take finish(first)
            take(ic) { second ->
                if (second == null) return@take finish(first)
                scope.launch {
                    val keep = withContext(Dispatchers.Default) {
                        val a = model.session.scoreShot(first, hint)
                        val b = model.session.scoreShot(second, hint)
                        val samePage = a != null && b != null && LiveTracker.similarity(a.second, b.second) > LiveTracker.DUPLICATE
                        if (samePage && b!!.first > a!!.first) second else first
                    }
                    (if (keep === first) second else first).delete()
                    finish(keep)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        var provider: ProcessCameraProvider? = null
        val job = scope.launch {
            val p = suspendCancellableCoroutine<ProcessCameraProvider> { cont ->
                val f = ProcessCameraProvider.getInstance(context)
                f.addListener({ cont.resume(f.get()) }, ContextCompat.getMainExecutor(context))
            }
            provider = p
            // Same 4:3 shape for all three streams, so the outline lines up with the preview and the photo.
            fun shape(size: android.util.Size? = null) = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .apply { if (size != null) setResolutionStrategy(ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)) }
                .build()
            val preview = Preview.Builder().setResolutionSelector(shape()).build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val ic = ImageCapture.Builder()
                .setResolutionSelector(shape())
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setJpegQuality(95)
                .build()
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(shape(android.util.Size(640, 480)))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(executor) { img ->
                try {
                    // Full analysis resolution (640 px): page details must be legible to spot repeats.
                    val rgb = img.toSmallRgb(640)
                    val gray = Mat(); Imgproc.cvtColor(rgb, gray, Imgproc.COLOR_RGB2GRAY)
                    val now = SystemClock.uptimeMillis()
                    if (undo.getAndSet(false)) tracker.undoLast()
                    if (markManual.getAndSet(false)) tracker.markTaken(tracker.pageNow(gray, rgb), now)
                    tracker.autoCapture = autoFlag.get() && !busyFlag.get()
                    val u = tracker.onFrame(gray, now, rgb)
                    val norm = u.quad?.let { q ->
                        FloatArray(8) { i -> (if (i % 2 == 0) q.pts[i / 2].x / gray.cols() else q.pts[i / 2].y / gray.rows()).toFloat() }
                    }
                    val aspect = gray.cols().toFloat() / gray.rows()
                    gray.release(); rgb.release()
                    main.post {
                        live = LiveView(u.state, norm, u.progress, aspect)
                        if (u.state == LiveTracker.State.CAPTURE) shoot(norm, manual = false)
                    }
                } catch (e: Exception) {
                    Log.e("Camera", "analysis", e)
                } finally {
                    img.close()
                }
            }
            try {
                p.unbindAll()
                camera = p.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, ic, analysis)
                capture = ic
            } catch (e: Exception) {
                Log.e("Camera", "bind", e)
                model.toast("Couldn't open the camera")
            }
        }
        previewView.setOnTouchListener { v, ev ->
            if (ev.action == android.view.MotionEvent.ACTION_UP) {
                val point = previewView.meteringPointFactory.createPoint(ev.x, ev.y)
                camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                v.performClick()
            }
            true
        }
        onDispose { job.cancel(); provider?.unbindAll(); executor.shutdown() }
    }

    val total = pages.size + busy
    fun done() = model.finishCapture()
    BackHandler { done() }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        PageOverlay(live, flash.value, auto)

        // Top: close, what to do now, flashlight.
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ done() }) { Icon(Icons.Outlined.Close, "Close", tint = Color.White) }
                Spacer(Modifier.weight(1f))
                IconButton({ torch = !torch; camera?.cameraControl?.enableTorch(torch) }) {
                    Icon(if (torch) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff, "Flashlight", tint = Color.White)
                }
            }
            StatusPill(live.state, auto, pagesSoFar = total, Modifier.align(Alignment.CenterHorizontally))
        }

        // Bottom: pages so far, shutter, done; auto/manual underneath.
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                .background(Color.Black.copy(alpha = 0.45f)).padding(top = 14.dp, bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    Modifier.size(60.dp).scale(pulse.value).clickable(enabled = total > 0) { done() },
                    contentAlignment = Alignment.Center,
                ) {
                    val last = pages.lastOrNull()
                    if (last != null) FileImage(
                        last.preview,
                        Modifier.size(width = 46.dp, height = 58.dp).clip(RoundedCornerShape(8.dp)).border(2.dp, Color.White, RoundedCornerShape(8.dp)),
                        maxLong = 200, version = last.version, contentScale = ContentScale.Crop,
                    )
                    if (busy > 0) CircularProgressIndicator(Modifier.size(26.dp), color = Color.White, strokeWidth = 3.dp)
                    if (total > 0) Text(
                        "$total", color = Color.Black, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopEnd).clip(CircleShape).background(Color.White).padding(horizontal = 7.dp, vertical = 1.dp),
                    )
                }
                Shutter(
                    progress = if (auto && live.state == LiveTracker.State.HOLD_STEADY) live.progress else 0f,
                    enabled = capture != null && !shooting,
                ) { shoot(live.quad, manual = true) }
                Box(Modifier.width(60.dp), contentAlignment = Alignment.Center) {
                    if (total > 0) TextButton({ done() }) { Text("Done", color = Color.White, fontWeight = FontWeight.SemiBold) }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.14f)).padding(3.dp),
            ) {
                for ((label, value) in listOf("Auto" to true, "Manual" to false)) {
                    val on = auto == value
                    Text(
                        label,
                        color = if (on) Color.Black else Color.White,
                        fontWeight = FontWeight.Medium,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clip(RoundedCornerShape(50))
                            .background(if (on) Color.White else Color.Transparent)
                            .clickable { auto = value; autoFlag.set(value); prefs.edit().putBoolean("auto", value).apply() }
                            .padding(horizontal = 18.dp, vertical = 7.dp),
                    )
                }
            }
        }
    }
}

/** What the tracker last reported, with the outline as fractions of the frame. */
private data class LiveView(
    val state: LiveTracker.State = LiveTracker.State.SEARCHING,
    val quad: FloatArray? = null,
    val progress: Float = 0f,
    /** Width / height of the analysed frame (the preview has the same shape). */
    val aspect: Float = 0.75f,
)

private val Accent = Color(0xFF5EEAD4)

/** The page outline over the preview: glides with the page, dims the rest, and fills as it gets ready. */
@Composable
private fun PageOverlay(live: LiveView, flash: Float, auto: Boolean) {
    // Glide between outlines rather than jumping with each analysed frame.
    val anim = remember { Animatable(1f) }
    var from by remember { mutableStateOf<FloatArray?>(null) }
    var to by remember { mutableStateOf<FloatArray?>(null) }
    val shownAlpha = remember { Animatable(0f) }
    LaunchedEffect(live.quad) {
        val target = live.quad
        if (target == null) { shownAlpha.animateTo(0f, tween(200)); return@LaunchedEffect }
        val cur = to?.let { t -> from?.let { f -> FloatArray(8) { f[it] + (t[it] - f[it]) * anim.value } } ?: t }
        from = if (shownAlpha.value < 0.05f) target else cur
        to = target
        anim.snapTo(0f)
        launch { shownAlpha.animateTo(1f, tween(150)) }
        anim.animateTo(1f, tween(110))
    }
    val ready = live.state == LiveTracker.State.HOLD_STEADY || live.state == LiveTracker.State.CAPTURE
    val done = live.state == LiveTracker.State.NEXT_PAGE || live.state == LiveTracker.State.ALREADY_SCANNED
    val color = when {
        done -> Color.White.copy(alpha = 0.55f)
        ready -> Accent
        else -> Color.White
    }

    Canvas(Modifier.fillMaxSize()) {
        // Where the camera picture sits inside the preview (fit, centred).
        val a = live.aspect
        val iw = minOf(size.width, size.height * a); val ih = iw / a
        val left = (size.width - iw) / 2f; val top = (size.height - ih) / 2f
        val f = from; val t = to
        if (f == null || t == null || shownAlpha.value <= 0.01f) return@Canvas
        val k = anim.value
        val pts = (0 until 4).map { i ->
            Offset(left + (f[i * 2] + (t[i * 2] - f[i * 2]) * k) * iw, top + (f[i * 2 + 1] + (t[i * 2 + 1] - f[i * 2 + 1]) * k) * ih)
        }
        val quad = Path().apply { moveTo(pts[0].x, pts[0].y); for (i in 1..3) lineTo(pts[i].x, pts[i].y); close() }
        val alpha = shownAlpha.value
        val outside = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(left, top, left + iw, top + ih)); addPath(quad)
        }
        drawPath(outside, Color.Black.copy(alpha = 0.38f * alpha))
        drawPath(quad, color.copy(alpha = (if (ready) 0.16f else 0.08f) * alpha))
        if (flash > 0f) drawPath(quad, Color.White.copy(alpha = 0.6f * flash))
        drawPath(quad, color.copy(alpha = alpha), style = Stroke(width = 3.dp.toPx(), join = StrokeJoin.Round))
        // Progress towards the automatic capture runs round the outline.
        if (auto && ready && live.progress > 0f) {
            val m = PathMeasure(); m.setPath(quad, false)
            val seg = Path(); m.getSegment(0f, m.length * live.progress, seg, true)
            drawPath(seg, Color.White.copy(alpha = alpha), style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        for (p in pts) {
            drawCircle(Color.White.copy(alpha = alpha), radius = 6.dp.toPx(), center = p)
            drawCircle(color.copy(alpha = alpha), radius = 4.dp.toPx(), center = p)
        }
    }
}

/** One short line saying what to do now. */
@Composable
private fun StatusPill(state: LiveTracker.State, auto: Boolean, pagesSoFar: Int, modifier: Modifier) {
    val (icon, text) = when (state) {
        LiveTracker.State.SEARCHING -> Icons.Outlined.CenterFocusWeak to if (pagesSoFar == 0) "Point the camera at a page" else "Next page, or tap Done"
        LiveTracker.State.MOVE_CLOSER -> Icons.Outlined.ZoomIn to "Move closer"
        LiveTracker.State.FIT_PAGE -> Icons.Outlined.CropFree to "Fit the whole page in view"
        LiveTracker.State.HOLD_STEADY -> if (auto) Icons.Outlined.PanTool to "Hold steady" else Icons.Outlined.PhotoCamera to "Tap the button to scan"
        LiveTracker.State.CAPTURE, LiveTracker.State.NEXT_PAGE -> Icons.Outlined.CheckCircle to "Got it · turn to the next page"
        LiveTracker.State.ALREADY_SCANNED -> Icons.Outlined.LibraryAddCheck to "Already scanned · turn the page"
    }
    AnimatedContent(text, transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) }, label = "status", modifier = modifier) { t ->
        Row(
            Modifier.padding(top = 6.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = if (state == LiveTracker.State.CAPTURE || state == LiveTracker.State.NEXT_PAGE) Accent else Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(t, color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
    }
}

/** The shutter, with a ring that fills as an automatic capture gets close. */
@Composable
private fun Shutter(progress: Float, enabled: Boolean, onClick: () -> Unit) {
    val ring by animateFloatAsState(progress, tween(120), label = "ring")
    Box(Modifier.size(80.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Color.White, style = Stroke(4.dp.toPx()))
            if (ring > 0f) drawArc(
                Accent, -90f, 360f * ring, useCenter = false,
                style = Stroke(5.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(if (enabled) Color.White else Color.Gray)
                .clickable(enabled = enabled, onClick = onClick),
        )
    }
}

/** The frame in colour (RGB), shrunk to ≈480 px on the long side and turned upright. */
private fun ImageProxy.toSmallRgb(maxLong: Int = 480): Mat {
    val plane = planes[0]
    val buf = plane.buffer
    val rs = plane.rowStride
    val full = Mat(height, width, CvType.CV_8UC4)
    val rowBytes = width * 4
    if (rs == rowBytes) {
        val all = ByteArray(rowBytes * height); buf.rewind(); buf.get(all, 0, all.size); full.put(0, 0, all)
    } else {
        val row = ByteArray(rowBytes)
        for (y in 0 until height) { buf.position(y * rs); buf.get(row, 0, rowBytes); full.put(y, 0, row) }
    }
    val k = maxLong.toDouble() / maxOf(width, height)
    val small = Mat(); Imgproc.resize(full, small, Size(), k, k, Imgproc.INTER_AREA); full.release()
    Imgproc.cvtColor(small, small, Imgproc.COLOR_RGBA2RGB)
    when (imageInfo.rotationDegrees) {
        90 -> Core.rotate(small, small, Core.ROTATE_90_CLOCKWISE)
        180 -> Core.rotate(small, small, Core.ROTATE_180)
        270 -> Core.rotate(small, small, Core.ROTATE_90_COUNTERCLOCKWISE)
    }
    return small
}
