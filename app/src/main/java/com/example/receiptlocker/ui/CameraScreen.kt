package com.example.receiptlocker.ui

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
        if (granted) Shooter(model)
        else Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Camera access is needed to scan.", color = Color.White, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Button({ ask.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            TextButton({ model.back() }) { Text("Not now", color = Color.White) }
        }
    }
}

/**
 * A plain camera: one full-resolution photo per page. Each photo is turned into a page
 * (found, straightened, cleaned up) in the background while the next one is lined up.
 */
@Composable
private fun Shooter(model: AppModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val pages by model.session.pages.collectAsState()
    val busy by model.capturesInProgress.collectAsState()

    var camera by remember { mutableStateOf<Camera?>(null) }
    var capture by remember { mutableStateOf<ImageCapture?>(null) }
    var torch by remember { mutableStateOf(false) }
    var shooting by remember { mutableStateOf(false) }
    val blink = remember { Animatable(0f) }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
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
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val ic = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setJpegQuality(95)
                .build()
            try {
                p.unbindAll()
                camera = p.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, ic)
                capture = ic
            } catch (e: Exception) {
                Log.e("Camera", "bind", e)
                model.toast("Couldn't open the camera")
            }
        }
        // Tap to focus there.
        previewView.setOnTouchListener { v, ev ->
            if (ev.action == android.view.MotionEvent.ACTION_UP) {
                val point = previewView.meteringPointFactory.createPoint(ev.x, ev.y)
                camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                v.performClick()
            }
            true
        }
        onDispose { job.cancel(); provider?.unbindAll() }
    }

    fun shoot() {
        val ic = capture ?: return
        if (shooting) return
        shooting = true
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        scope.launch { blink.snapTo(0.6f); blink.animateTo(0f, tween(250)) }
        val dir = File(context.cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "page-${System.currentTimeMillis()}.jpg")
        ic.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    shooting = false
                    model.addCapture(file)
                }
                override fun onError(e: ImageCaptureException) {
                    shooting = false
                    file.delete()
                    Log.e("Camera", "capture", e)
                    model.toast("Couldn't take the picture")
                }
            },
        )
    }

    val total = pages.size + busy
    fun done() = model.finishCapture()
    BackHandler { done() }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().alpha(blink.value).background(Color.White))

        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton({ done() }) { Icon(Icons.Outlined.Close, "Close", tint = Color.White) }
            Spacer(Modifier.weight(1f))
            IconButton({ torch = !torch; camera?.cameraControl?.enableTorch(torch) }) {
                Icon(if (torch) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff, "Flashlight", tint = Color.White)
            }
        }

        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                .background(Color.Black.copy(alpha = 0.35f)).padding(horizontal = 24.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Last page taken, with the count.
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                val last = pages.lastOrNull()
                if (last != null) FileImage(
                    last.preview,
                    Modifier.size(width = 46.dp, height = 56.dp).clip(RoundedCornerShape(8.dp)).border(2.dp, Color.White, RoundedCornerShape(8.dp)),
                    maxLong = 200, version = last.version, contentScale = ContentScale.Crop,
                )
                if (busy > 0) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 3.dp)
                if (total > 0) Text(
                    "$total", color = Color.Black, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).clip(CircleShape).background(Color.White).padding(horizontal = 7.dp, vertical = 1.dp),
                )
            }
            // Shutter.
            Box(
                Modifier.size(78.dp).border(4.dp, Color.White, CircleShape).padding(7.dp).clip(CircleShape)
                    .background(if (capture != null && !shooting) Color.White else Color.Gray)
                    .clickable(enabled = capture != null && !shooting) { shoot() },
            )
            Box(Modifier.width(56.dp), contentAlignment = Alignment.Center) {
                if (total > 0) TextButton({ done() }) { Text("Done", color = Color.White, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}
