package com.example.receiptlocker.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.receiptlocker.AppModel

private val Handle = Color(0xFF7DD8C7)

/** Drag the four corners of a page to fix a crop the detector got wrong. */
@Composable
fun CropScreen(model: AppModel, pageId: String) {
    val pages by model.session.pages.collectAsState()
    val page = pages.firstOrNull { it.id == pageId } ?: run { model.back(); return }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(page.frame) { bmp = loadBitmap(page.frame, 1600) }
    // Corners in frame pixels.
    val quad = remember(pageId) { mutableStateOf(page.quad.copyOf()) }
    var dragging by remember { mutableIntStateOf(-1) }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ model.back() }) { Icon(Icons.Outlined.Close, "Cancel", tint = Color.White) }
            Text("Drag the corners to the page edges", color = Color.White)
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp)) {
            val b = bmp
            if (b != null) {
                var area by remember { mutableStateOf(IntSize.Zero) }
                val fw = page.frameW.toFloat(); val fh = page.frameH.toFloat()
                val scale = if (area.width == 0) 1f else minOf(area.width / fw, area.height / fh)
                val ox = (area.width - fw * scale) / 2; val oy = (area.height - fh * scale) / 2
                fun toView(i: Int) = Offset(ox + quad.value[i * 2] * scale, oy + quad.value[i * 2 + 1] * scale)

                Canvas(
                    Modifier.fillMaxSize()
                        .onSizeChanged { area = it }
                        .pointerInput(scale) {
                            detectDragGestures(
                                onDragStart = { pos ->
                                    val near = (0..3).minBy { (toView(it) - pos).getDistance() }
                                    dragging = if ((toView(near) - pos).getDistance() < 64.dp.toPx()) near else -1
                                },
                                onDragEnd = { dragging = -1 },
                                onDragCancel = { dragging = -1 },
                            ) { change, amount ->
                                if (dragging < 0) return@detectDragGestures
                                change.consume()
                                val q = quad.value.copyOf()
                                q[dragging * 2] = (q[dragging * 2] + amount.x / scale).coerceIn(0f, fw - 1)
                                q[dragging * 2 + 1] = (q[dragging * 2 + 1] + amount.y / scale).coerceIn(0f, fh - 1)
                                quad.value = q
                            }
                        },
                ) {
                    drawImage(
                        b.asImageBitmap(),
                        dstOffset = IntOffset(ox.toInt(), oy.toInt()),
                        dstSize = IntSize((fw * scale).toInt(), (fh * scale).toInt()),
                    )
                    val path = Path().apply {
                        moveTo(toView(0).x, toView(0).y); for (i in 1..3) lineTo(toView(i).x, toView(i).y); close()
                    }
                    // Dim what's outside the page.
                    val shade = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(androidx.compose.ui.geometry.Rect(Offset(ox, oy), Size(fw * scale, fh * scale)))
                        addPath(path)
                    }
                    drawPath(shade, Color.Black.copy(alpha = 0.5f))
                    drawPath(path, Handle, style = Stroke(2.5.dp.toPx()))
                    for (i in 0..3) {
                        val r = if (i == dragging) 16.dp.toPx() else 12.dp.toPx()
                        drawCircle(Color.Black.copy(alpha = 0.4f), r + 3.dp.toPx(), toView(i))
                        drawCircle(Handle, r, toView(i), style = Stroke(3.dp.toPx()))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
            OutlinedButton({
                val w = page.frameW - 1f; val h = page.frameH - 1f
                quad.value = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
            }, Modifier.weight(1f)) { Text("Whole picture", color = Color.White) }
            Spacer(Modifier.width(12.dp))
            Button({ model.session.setQuad(pageId, quad.value); model.back() }, Modifier.weight(1f)) { Text("Apply") }
        }
    }
}
