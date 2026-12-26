package com.heavenly.skitracker.ui

import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.heavenly.skitracker.data.*
import com.heavenly.skitracker.geo.ThinPlateSpline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

@Composable
fun OfficialTrailMapView(
    dataset: ResortDataset,
    overlayMode: OverlayMode,
    currentPoint: TrackPoint?,
    isOutsideResort: Boolean,
    visibleTracks: List<RenderTrack>,
    selectedFeature: SelectedFeature?,
    focusTarget: FocusTarget?,
    isDemoMode: Boolean,
    onSelectFeature: (SelectedFeature?) -> Unit,
    onLongPressUv: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var mapBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(dataset.resortId) {
        mapBitmap = withContext(Dispatchers.IO) {
            context.assets.open(dataset.resortId.mapAsset).use { stream ->
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeStream(stream, null, opts)?.asImageBitmap()
            }
        }
    }

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1.15f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    // Pulsing animation for live GPS halo & selected highlight
    val infiniteTransition = rememberInfiniteTransition(label = "gps_pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_val"
    )

    // Compute fitted image rectangle at scale=1
    fun computeBaseRect(vp: IntSize, imgW: Int, imgH: Int): Pair<Offset, Offset> {
        if (vp.width == 0 || vp.height == 0 || imgW == 0 || imgH == 0) {
            return Offset.Zero to Offset(1f, 1f)
        }
        val vpAspect = vp.width.toFloat() / vp.height.toFloat()
        val imgAspect = imgW.toFloat() / imgH.toFloat()
        val drawW: Float
        val drawH: Float
        if (imgAspect > vpAspect) {
            // Fit height so user sees rich portion of the wide panorama, or fit width?
            // Fit width at 1.0 so entire resort is visible when fully zoomed out!
            drawW = vp.width.toFloat()
            drawH = drawW / imgAspect
        } else {
            drawH = vp.height.toFloat()
            drawW = drawH * imgAspect
        }
        val left = (vp.width - drawW) / 2f
        val top = (vp.height - drawH) / 2f
        return Offset(left, top) to Offset(drawW, drawH)
    }

    fun uvToScreen(u: Float, v: Float, vp: IntSize, imgW: Int, imgH: Int, sc: Float, p: Offset): Offset {
        val (baseOrigin, baseSize) = computeBaseRect(vp, imgW, imgH)
        val cx = vp.width / 2f
        val cy = vp.height / 2f
        val bx = baseOrigin.x + u * baseSize.x
        val by = baseOrigin.y + v * baseSize.y
        return Offset(
            cx + (bx - cx) * sc + p.x,
            cy + (by - cy) * sc + p.y
        )
    }

    fun screenToUv(sx: Float, sy: Float, vp: IntSize, imgW: Int, imgH: Int, sc: Float, p: Offset): Pair<Float, Float> {
        val (baseOrigin, baseSize) = computeBaseRect(vp, imgW, imgH)
        val cx = vp.width / 2f
        val cy = vp.height / 2f
        val bx = cx + (sx - cx - p.x) / sc
        val by = cy + (sy - cy - p.y) / sc
        return ((bx - baseOrigin.x) / baseSize.x) to ((by - baseOrigin.y) / baseSize.y)
    }

    fun clampPan(p: Offset, sc: Float, vp: IntSize, imgW: Int, imgH: Int): Offset {
        val (_, baseSize) = computeBaseRect(vp, imgW, imgH)
        val maxX = max(vp.width * 0.45f, (baseSize.x * sc - vp.width * 0.4f) / 2f)
        val maxY = max(vp.height * 0.45f, (baseSize.y * sc - vp.height * 0.4f) / 2f)
        return Offset(p.x.coerceIn(-maxX, maxX), p.y.coerceIn(-maxY, maxY))
    }

    // Respond to focus requests (from directory tap or Center on Me)
    LaunchedEffect(focusTarget?.nonce, viewportSize, mapBitmap) {
        val target = focusTarget ?: return@LaunchedEffect
        val bmp = mapBitmap ?: return@LaunchedEffect
        if (viewportSize.width == 0) return@LaunchedEffect
        val newScale = target.zoomOfficial.coerceIn(1.0f, 7.0f)
        val (baseOrigin, baseSize) = computeBaseRect(viewportSize, bmp.width, bmp.height)
        val cx = viewportSize.width / 2f
        val cy = viewportSize.height / 2f
        val bx = baseOrigin.x + target.u * baseSize.x
        val by = baseOrigin.y + target.v * baseSize.y
        val desiredPan = Offset(-(bx - cx) * newScale, -(by - cy) * newScale)
        scale = newScale
        pan = clampPan(desiredPan, newScale, viewportSize, bmp.width, bmp.height)
    }

    val latestDataset by rememberUpdatedState(dataset)
    val latestOverlayMode by rememberUpdatedState(overlayMode)
    val latestDemoMode by rememberUpdatedState(isDemoMode)

    // Pre-allocated native Paints for crisp lift badges & groomed stars
    val pillBgPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xD90A192F.toInt()
            style = Paint.Style.FILL
        }
    }
    val pillTextPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 26f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
    }
    val starPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF00E5FF.toInt()
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            setShadowLayer(4f, 0f, 0f, android.graphics.Color.BLACK)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SkiColors.NavyDeep)
            .onSizeChanged { viewportSize = it }
    ) {
        val bmp = mapBitmap
        if (bmp == null) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = SkiColors.StatusGroomed
            )
            return@Box
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(bmp) {
                    detectTransformGestures { centroid, panChange, zoomChange, _ ->
                        val oldScale = scale
                        val newScale = (oldScale * zoomChange).coerceIn(1.0f, 7.5f)
                        val cx = viewportSize.width / 2f
                        val cy = viewportSize.height / 2f
                        val factor = newScale / oldScale
                        // Keep zoom anchored around pinch centroid
                        val adjustedPan = Offset(
                            (pan.x - (centroid.x - cx)) * factor + (centroid.x - cx) + panChange.x,
                            (pan.y - (centroid.y - cy)) * factor + (centroid.y - cy) + panChange.y
                        )
                        scale = newScale
                        pan = clampPan(adjustedPan, newScale, viewportSize, bmp.width, bmp.height)
                    }
                }
                .pointerInput(bmp) {
                    detectTapGestures(
                        onDoubleTap = { tapOffset ->
                            val newScale = if (scale < 2.6f) 3.4f else 1.15f
                            if (newScale <= 1.2f) {
                                scale = 1.15f
                                pan = Offset.Zero
                            } else {
                                val cx = viewportSize.width / 2f
                                val cy = viewportSize.height / 2f
                                val factor = newScale / scale
                                val newPan = Offset(
                                    (pan.x - (tapOffset.x - cx)) * factor,
                                    (pan.y - (tapOffset.y - cy)) * factor
                                )
                                scale = newScale
                                pan = clampPan(newPan, newScale, viewportSize, bmp.width, bmp.height)
                            }
                        },
                        onLongPress = { offset ->
                            if (latestDemoMode) {
                                val (u, v) = screenToUv(offset.x, offset.y, viewportSize, bmp.width, bmp.height, scale, pan)
                                if (u in 0.02f..0.98f && v in 0.05f..0.98f) {
                                    onLongPressUv(u, v)
                                }
                            }
                        },
                        onTap = { offset ->
                            val ds = latestDataset
                            val hitThresholdPx = 38f
                            var bestDist = hitThresholdPx
                            var hit: SelectedFeature? = null

                            // Hit-test lifts first (slightly higher priority)
                            for (lift in ds.lifts) {
                                if (lift.uv.size < 2) continue
                                for (i in 0 until lift.uv.size - 1) {
                                    val a = uvToScreen(lift.uv[i].first, lift.uv[i].second, viewportSize, bmp.width, bmp.height, scale, pan)
                                    val b = uvToScreen(lift.uv[i + 1].first, lift.uv[i + 1].second, viewportSize, bmp.width, bmp.height, scale, pan)
                                    val d = ThinPlateSpline.distancePointToSegment2D(offset.x, offset.y, a.x, a.y, b.x, b.y)
                                    if (d < bestDist) {
                                        bestDist = d
                                        hit = SelectedFeature.Lift(lift)
                                    }
                                }
                            }

                            // Hit-test trails
                            for (trail in ds.trails) {
                                if (trail.uv.size < 2) continue
                                if (latestOverlayMode == OverlayMode.OPEN_AND_GROOMED && !trail.isOpen) continue
                                for (i in 0 until trail.uv.size - 1) {
                                    val a = uvToScreen(trail.uv[i].first, trail.uv[i].second, viewportSize, bmp.width, bmp.height, scale, pan)
                                    val b = uvToScreen(trail.uv[i + 1].first, trail.uv[i + 1].second, viewportSize, bmp.width, bmp.height, scale, pan)
                                    val d = ThinPlateSpline.distancePointToSegment2D(offset.x, offset.y, a.x, a.y, b.x, b.y)
                                    if (d < bestDist) {
                                        bestDist = d
                                        hit = SelectedFeature.Trail(trail)
                                    }
                                }
                            }
                            onSelectFeature(hit)
                        }
                    )
                }
        ) {
            val topLeft = uvToScreen(0f, 0f, viewportSize, bmp.width, bmp.height, scale, pan)
            val bottomRight = uvToScreen(1f, 1f, viewportSize, bmp.width, bmp.height, scale, pan)
            val dstW = (bottomRight.x - topLeft.x).roundToInt().coerceAtLeast(1)
            val dstH = (bottomRight.y - topLeft.y).roundToInt().coerceAtLeast(1)

            // 1. Official 2026-2027 Heavenly Trail Map Artwork
            drawImage(
                image = bmp,
                dstOffset = IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()),
                dstSize = IntSize(dstW, dstH),
                filterQuality = FilterQuality.Medium
            )

            // Helper to build Compose Path from normalized UV polyline
            fun buildUvPath(uvPts: List<Pair<Float, Float>>): Path {
                val path = Path()
                uvPts.forEachIndexed { idx, (u, v) ->
                    val p = uvToScreen(u, v, viewportSize, bmp.width, bmp.height, scale, pan)
                    if (idx == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                return path
            }

            val closedDash = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
            val groomedDash = PathEffect.dashPathEffect(floatArrayOf(18f, 6f), 0f)
            val selectedTrailId = (selectedFeature as? SelectedFeature.Trail)?.trail?.id
            val selectedLiftId = (selectedFeature as? SelectedFeature.Lift)?.lift?.id

            // 2. Live Trail Status Overlays (warped onto official trail map)
            if (overlayMode == OverlayMode.ALL_STATUS || overlayMode == OverlayMode.OPEN_AND_GROOMED) {
                for (trail in dataset.trails) {
                    if (trail.uv.size < 2) continue
                    val isSelected = trail.id == selectedTrailId
                    if (overlayMode == OverlayMode.OPEN_AND_GROOMED && !trail.isOpen && !isSelected) continue

                    val path = buildUvPath(trail.uv)
                    val baseWidth = (2.4f + scale * 0.9f).coerceIn(2.8f, 7.5f)

                    when {
                        isSelected -> {
                            drawPath(path, SkiColors.HighlightGold.copy(alpha = 0.92f), style = Stroke(baseWidth + 8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            drawPath(path, SkiColors.forDifficulty(trail.difficulty), style = Stroke(baseWidth + 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                        trail.isOpen && trail.isGroomed -> {
                            // Unmistakable Corduroy Cyan glow for Groomed & Open runs!
                            drawPath(path, SkiColors.StatusGroomed.copy(alpha = 0.65f), style = Stroke(baseWidth + 7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            drawPath(path, SkiColors.forDifficulty(trail.difficulty).copy(alpha = 0.92f), style = Stroke(baseWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            drawPath(path, Color.White.copy(alpha = 0.7f), style = Stroke(1.6f, pathEffect = groomedDash))
                        }
                        trail.isOpen -> {
                            drawPath(path, Color.White.copy(alpha = 0.55f), style = Stroke(baseWidth + 3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            drawPath(path, SkiColors.forDifficulty(trail.difficulty).copy(alpha = 0.80f), style = Stroke(baseWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                        else -> {
                            // Closed trail: dimmed translucent red-gray dashed line
                            drawPath(
                                path,
                                SkiColors.StatusClosed.copy(alpha = 0.50f),
                                style = Stroke(baseWidth * 0.85f, cap = StrokeCap.Round, pathEffect = closedDash)
                            )
                        }
                    }

                    // Draw groomed star badge on groomed runs when zoomed in slightly
                    if (trail.isOpen && trail.isGroomed && scale >= 1.35f) {
                        val pt = uvToScreen(trail.labelU, trail.labelV, viewportSize, bmp.width, bmp.height, scale, pan)
                        drawIntoCanvas { canvas ->
                            canvas.nativeCanvas.drawText("★", pt.x, pt.y + 8f, starPaint)
                        }
                    }
                }
            }

            // 3. Live Lift Status Overlays & Terminal Status Badges
            if (overlayMode != OverlayMode.CLEAN_MAP) {
                for (lift in dataset.lifts) {
                    if (lift.uv.size < 2) continue
                    val isSelected = lift.id == selectedLiftId
                    val path = buildUvPath(lift.uv)
                    val statusColor = SkiColors.forLiftStatus(lift.status)
                    val liftWidth = (3.2f + scale * 1.0f).coerceIn(3.5f, 8.5f)

                    if (isSelected) {
                        drawPath(path, SkiColors.HighlightGold, style = Stroke(liftWidth + 8f, cap = StrokeCap.Round))
                    } else {
                        drawPath(path, Color.Black.copy(alpha = 0.55f), style = Stroke(liftWidth + 3.5f, cap = StrokeCap.Round))
                    }
                    drawPath(
                        path,
                        statusColor.copy(alpha = if (lift.status == LiftStatus.CLOSED) 0.72f else 0.95f),
                        style = Stroke(
                            width = liftWidth,
                            cap = StrokeCap.Round,
                            pathEffect = if (lift.status == LiftStatus.CLOSED) closedDash else null
                        )
                    )

                    // Lift terminal circles
                    val pStart = uvToScreen(lift.uv.first().first, lift.uv.first().second, viewportSize, bmp.width, bmp.height, scale, pan)
                    val pEnd = uvToScreen(lift.uv.last().first, lift.uv.last().second, viewportSize, bmp.width, bmp.height, scale, pan)
                    drawCircle(Color.White, radius = liftWidth * 0.95f, center = pStart)
                    drawCircle(statusColor, radius = liftWidth * 0.65f, center = pStart)
                    drawCircle(Color.White, radius = liftWidth * 0.95f, center = pEnd)
                    drawCircle(statusColor, radius = liftWidth * 0.65f, center = pEnd)

                    // Compact lift status pill badge (when zoomed in or major lift)
                    val isMajorLift = lift.type in listOf("gondola", "tram", "six", "quad")
                    if (scale >= 1.7f || (isMajorLift && scale >= 1.15f)) {
                        val mid = uvToScreen(lift.centerU, lift.centerV, viewportSize, bmp.width, bmp.height, scale, pan)
                        val waitTag = lift.waitMinutes?.takeIf { it > 0 }?.let { " ${it}m" } ?: ""
                        val shortStatus = when (lift.status) {
                            LiftStatus.OPEN -> "OPEN$waitTag"
                            LiftStatus.SCHEDULED -> "SCHED"
                            LiftStatus.ON_HOLD -> "HOLD"
                            LiftStatus.CLOSED -> "CLOSED"
                            LiftStatus.UNKNOWN -> "?"
                        }
                        val label = if (scale >= 2.1f) "${lift.officialName} · $shortStatus" else shortStatus
                        drawIntoCanvas { canvas ->
                            pillTextPaint.textSize = if (scale >= 2.1f) 24f else 20f
                            val textW = pillTextPaint.measureText(label)
                            val dotR = 6f
                            val padX = 10f
                            val boxW = textW + dotR * 2 + padX * 2.4f
                            val boxH = if (scale >= 2.1f) 34f else 28f
                            val left = mid.x - boxW / 2f
                            val top = mid.y - boxH / 2f
                            canvas.nativeCanvas.drawRoundRect(left, top, left + boxW, top + boxH, 12f, 12f, pillBgPaint)
                            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = SkiColors.forLiftStatusAndroidInt(lift.status)
                            }
                            canvas.nativeCanvas.drawCircle(left + padX + dotR, mid.y, dotR, dotPaint)
                            canvas.nativeCanvas.drawText(
                                label,
                                left + padX + dotR * 2 + 6f,
                                mid.y + pillTextPaint.textSize * 0.35f,
                                pillTextPaint
                            )
                        }
                    }
                }
            }

            // 4. Recorded Ski Breadcrumb Tracks (multi-day support, color-coded)
            for (track in visibleTracks) {
                if (track.points.size < 2) continue
                val trackPath = Path()
                track.points.forEachIndexed { idx, pt ->
                    val s = uvToScreen(pt.u, pt.v, viewportSize, bmp.width, bmp.height, scale, pan)
                    if (idx == 0) trackPath.moveTo(s.x, s.y) else trackPath.lineTo(s.x, s.y)
                }
                val baseW = if (track.isToday) 6f else 4.5f
                val alpha = if (track.isToday) 0.96f else 0.78f
                drawPath(trackPath, Color.Black.copy(alpha = 0.45f), style = Stroke(baseW + 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(trackPath, Color(track.colorArgb).copy(alpha = alpha), style = Stroke(baseW, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }

            // 5. Live GPS User Dot (large, DPI-scaled for goggle visibility) + Pulsing Ring + Heading Cone
            if (currentPoint != null && !isOutsideResort) {
                val pos = uvToScreen(currentPoint.u, currentPoint.v, viewportSize, bmp.width, bmp.height, scale, pan)
                val dp = density // Canvas DrawScope density (px per dp)

                // Pulsing sonar ring
                val pulseR = (18f + pulse * 36f) * dp
                drawCircle(
                    color = SkiColors.GpsBlue.copy(alpha = (1f - pulse) * 0.42f),
                    radius = pulseR,
                    center = pos
                )

                // Directional heading cone rotated to match resort panorama orientation
                val mapHeadingDeg = (currentPoint.bearingDeg + dataset.resortId.panoramaHeadingOffsetDeg) % 360f
                val rad = Math.toRadians(mapHeadingDeg.toDouble() - 90.0)
                val spread = Math.toRadians(30.0)
                val coneLen = 46f * dp
                val conePath = Path().apply {
                    moveTo(pos.x, pos.y)
                    lineTo(pos.x + (cos(rad - spread) * coneLen).toFloat(), pos.y + (sin(rad - spread) * coneLen).toFloat())
                    lineTo(pos.x + (cos(rad + spread) * coneLen).toFloat(), pos.y + (sin(rad + spread) * coneLen).toFloat())
                    close()
                }
                drawPath(
                    conePath,
                    brush = Brush.radialGradient(
                        colors = listOf(SkiColors.GpsBlue.copy(alpha = 0.78f), Color.Transparent),
                        center = pos,
                        radius = coneLen
                    )
                )

                // Bold outer shadow, crisp white ring, large vivid blue center
                drawCircle(Color.Black.copy(alpha = 0.45f), radius = 19f * dp, center = pos)
                drawCircle(Color.White, radius = 16.5f * dp, center = pos)
                drawCircle(SkiColors.GpsBlue, radius = 12f * dp, center = pos)
                drawCircle(Color.White.copy(alpha = 0.75f), radius = 3.5f * dp, center = Offset(pos.x - 3.5f * dp, pos.y - 3.5f * dp))
            }
        }
    }
}
