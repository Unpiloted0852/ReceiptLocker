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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.example.receiptlocker.AppModel

private val Handle = Color(0xFF7DD8C7)

/**
 * A round magnifier above the finger (below it near the top edge) showing the corner being
 * dragged, enlarged, with a crosshair on its exact position: the finger hides the real one.
 */
private fun DrawScope.magnifier(
    img: ImageBitmap, fw: Float, fh: Float, scale: Float, q: FloatArray, corner: Int, at: Offset,
) {
    val r = 64.dp.toPx()
    val lift = r + 56.dp.toPx() // clear of a fingertip
    var c = Offset(at.x, at.y - lift)
    if (c.y - r < 0f) c = Offset(at.x, at.y + lift)
    c = Offset(c.x.coerceIn(r, size.width - r), c.y.coerceIn(r, size.height - r))
    val zoom = scale * 3f // screen pixels per picture pixel inside the magnifier
    val qx = q[corner * 2]; val qy = q[corner * 2 + 1]
    fun map(i: Int) = Offset(c.x + (q[i * 2] - qx) * zoom, c.y + (q[i * 2 + 1] - qy) * zoom)
    val circle = Path().apply { addOval(Rect(c, r)) }

    drawCircle(Color.Black.copy(alpha = 0.35f), r + 4.dp.toPx(), c.copy(y = c.y + 2.dp.toPx()))
    clipPath(circle) {
        drawRect(Color(0xFF202020), Offset(c.x - r, c.y - r), Size(2 * r, 2 * r))
        // Only the part of the picture that shows inside the circle.
        val bs = img.width / fw
        val half = r / zoom
        val x0 = (qx - half).coerceAtLeast(0f); val y0 = (qy - half).coerceAtLeast(0f)
        val x1 = (qx + half).coerceAtMost(fw); val y1 = (qy + half).coerceAtMost(fh)
        if (x1 > x0 && y1 > y0) {
            drawImage(
                img,
                srcOffset = IntOffset((x0 * bs).toInt(), (y0 * bs).toInt()),
                srcSize = IntSize(((x1 - x0) * bs).toInt().coerceAtLeast(1), ((y1 - y0) * bs).toInt().coerceAtLeast(1)),
                dstOffset = IntOffset((c.x + (x0 - qx) * zoom).toInt(), (c.y + (y0 - qy) * zoom).toInt()),
                dstSize = IntSize(((x1 - x0) * zoom).toInt(), ((y1 - y0) * zoom).toInt()),
                filterQuality = FilterQuality.High,
            )
        }
        val edges = Path().apply { moveTo(map(0).x, map(0).y); for (i in 1..3) lineTo(map(i).x, map(i).y); close() }
        drawPath(edges, Color.Black.copy(alpha = 0.5f), style = Stroke(4.dp.toPx()))
        drawPath(edges, Handle, style = Stroke(2.dp.toPx()))
        // Crosshair on the corner's exact spot.
        val arm = 12.dp.toPx(); val gap = 3.dp.toPx()
        for ((w, col) in listOf(3.dp.toPx() to Color.Black.copy(alpha = 0.6f), 1.5.dp.toPx() to Color.White)) {
            drawLine(col, Offset(c.x - arm, c.y), Offset(c.x - gap, c.y), w)
            drawLine(col, Offset(c.x + gap, c.y), Offset(c.x + arm, c.y), w)
            drawLine(col, Offset(c.x, c.y - arm), Offset(c.x, c.y - gap), w)
            drawLine(col, Offset(c.x, c.y + gap), Offset(c.x, c.y + arm), w)
        }
    }
    drawCircle(Color.White, r, c, style = Stroke(3.dp.toPx()))
}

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
        // No padding here: the margin around the picture must still take touches, since a
        // corner can sit just outside the picture.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val b = bmp
            val img = remember(b) { b?.asImageBitmap() }
            if (b != null && img != null) {
                var area by remember { mutableStateOf(IntSize.Zero) }
                val fw = page.frameW.toFloat(); val fh = page.frameH.toFloat()
                val margin = with(LocalDensity.current) { 24.dp.toPx() }
                val scale = if (area.width == 0) 1f else minOf((area.width - 2 * margin) / fw, (area.height - 2 * margin) / fh)
                val ox = (area.width - fw * scale) / 2; val oy = (area.height - fh * scale) / 2
                val handleReach = with(LocalDensity.current) { 40.dp.toPx() }
                fun toView(i: Int) = Offset(ox + quad.value[i * 2] * scale, oy + quad.value[i * 2 + 1] * scale)
                var origin by remember { mutableStateOf(Offset.Zero) }
                // Corners near the screen's sides sit where swiping in means Back: keep the
                // areas around them for dragging instead (kept up to date as they move).
                val view = LocalView.current
                SideEffect {
                    view.systemGestureExclusionRects = (0..3).map { i ->
                        val c = toView(i) + origin
                        android.graphics.Rect((c.x - handleReach).toInt(), (c.y - handleReach).toInt(), (c.x + handleReach).toInt(), (c.y + handleReach).toInt())
                    }
                }
                DisposableEffect(view) { onDispose { view.systemGestureExclusionRects = emptyList() } }

                Canvas(
                    Modifier.fillMaxSize()
                        .onSizeChanged { area = it }
                        .onGloballyPositioned { origin = it.positionInRoot() }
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
                        img,
                        dstOffset = IntOffset(ox.toInt(), oy.toInt()),
                        dstSize = IntSize((fw * scale).toInt(), (fh * scale).toInt()),
                        filterQuality = FilterQuality.High,
                    )
                    val path = Path().apply {
                        moveTo(toView(0).x, toView(0).y); for (i in 1..3) lineTo(toView(i).x, toView(i).y); close()
                    }
                    // Dim what's outside the page.
                    val shade = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset(ox, oy), Size(fw * scale, fh * scale)))
                        addPath(path)
                    }
                    drawPath(shade, Color.Black.copy(alpha = 0.5f))
                    drawPath(path, Handle, style = Stroke(2.5.dp.toPx()))
                    for (i in 0..3) {
                        val r = if (i == dragging) 16.dp.toPx() else 12.dp.toPx()
                        drawCircle(Color.Black.copy(alpha = 0.4f), r + 3.dp.toPx(), toView(i))
                        drawCircle(Handle, r, toView(i), style = Stroke(3.dp.toPx()))
                    }
                    if (dragging >= 0) magnifier(img, fw, fh, scale, quad.value, dragging, toView(dragging))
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
