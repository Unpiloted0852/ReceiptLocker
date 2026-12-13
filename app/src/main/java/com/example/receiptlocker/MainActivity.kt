package com.example.receiptlocker

import android.util.Log
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.receiptlocker.ui.AppTheme
import com.example.receiptlocker.ui.CameraScreen
import com.example.receiptlocker.ui.CropScreen
import com.example.receiptlocker.ui.DocumentScreen
import com.example.receiptlocker.ui.LibraryScreen
import com.example.receiptlocker.ui.ReviewScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val model: AppModel by viewModels()

    private var scanAppend = false
    private val scanResult = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode != RESULT_OK) return@registerForActivityResult
        val pages = GmsDocumentScanningResult.fromActivityResultIntent(r.data)?.pages.orEmpty()
        model.addScanned(pages.map { it.imageUri }, scanAppend)
    }

    private fun openScanner(append: Boolean) {
        val options = GmsDocumentScannerOptions.Builder()
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .setGalleryImportAllowed(true)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                scanAppend = append
                scanResult.launch(IntentSenderRequest.Builder(sender).build())
            }
            .addOnFailureListener { e ->
                Log.w("Scanner", "document scanner unavailable, using the camera", e)
                model.openCamera(append)
            }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        Updater.checkInBackground(this)
        model.openScanner = ::openScanner
        if (savedInstanceState == null) handleShare(intent)
        setContent {
            AppTheme {
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(Unit) { model.messageFlow.collect { snackbar.showSnackbar(it) } }
                BackHandler(enabled = model.backStack.size > 1) { model.back() }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Box(Modifier.fillMaxSize()) {
                AnimatedContent(
                    targetState = model.screen,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "screen",
                ) { s ->
                    when (s) {
                        Screen.Library -> LibraryScreen(model)
                        Screen.Camera -> CameraScreen(model)
                        Screen.Review -> ReviewScreen(model)
                        is Screen.Crop -> CropScreen(model, s.pageId)
                        is Screen.Document -> DocumentScreen(model, s.id)
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp))
                }
                }
            }
        }
    }

    override fun onDestroy() {
        if (model.openScanner != null) model.openScanner = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** PDFs and pictures shared to the app from elsewhere. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val uri: Uri = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)) ?: return
        val type = intent.type ?: contentResolver.getType(uri) ?: ""
        if (type == "application/pdf") model.importPdf(uri)
        else if (type.startsWith("image/")) model.addPages(listOf(uri))
    }
}
