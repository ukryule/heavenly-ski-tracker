package com.heavenly.skitracker.ui

import android.graphics.*
import android.view.MotionEvent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.heavenly.skitracker.data.*
import com.heavenly.skitracker.geo.ThinPlateSpline
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import java.io.File
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private val ESRI_TOPO_SOURCE: OnlineTileSourceBase = object : XYTileSource(
    "EsriWorldTopo",
    1,
    18,
    256,
    "",
    arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/"),
    "© Esri, USGS, NOAA, OpenStreetMap"
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        // Esri ArcGIS tile path order is {z}/{y}/{x}
        return "$baseUrl${MapTileIndex.getZoom(pMapTileIndex)}/${MapTileIndex.getY(pMapTileIndex)}/${MapTileIndex.getX(pMapTileIndex)}"
    }
}

private val ESRI_SATELLITE_SOURCE: OnlineTileSourceBase = object : XYTileSource(
    "EsriWorldImagery",
    1,
    18,
    256,
    "",
    arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"),
    "© Esri, Maxar, Earthstar Geographics"
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        return "$baseUrl${MapTileIndex.getZoom(pMapTileIndex)}/${MapTileIndex.getY(pMapTileIndex)}/${MapTileIndex.getX(pMapTileIndex)}"
    }
}

private val OPENTOPO_SOURCE: OnlineTileSourceBase = object : XYTileSource(
    "OpenTopoMap",
    1,
    17,
    256,
    ".png",
    arrayOf(
        "https://a.tile.opentopomap.org/",
        "https://b.tile.opentopomap.org/",
        "https://c.tile.opentopomap.org/"
    ),
    "© OpenStreetMap contributors, SRTM | © OpenTopoMap"
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        return "$baseUrl${MapTileIndex.getZoom(pMapTileIndex)}/${MapTileIndex.getX(pMapTileIndex)}/${MapTileIndex.getY(pMapTileIndex)}.png"
    }
}

@Composable
fun OsmSkiMapView(
    dataset: ResortDataset,
    overlayMode: OverlayMode,
    tileStyle: OsmTileStyle,
    currentPoint: TrackPoint?,
    visibleTracks: List<RenderTrack>,
    selectedFeature: SelectedFeature?,
    focusTarget: FocusTarget?,
    isDemoMode: Boolean,
    onSelectFeature: (SelectedFeature?) -> Unit,
    onLongPressLatLon: (Double, Double) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // Configure OSMDroid tile cache cleanly once
    remember {
        val cfg = Configuration.getInstance()
        cfg.userAgentValue = "HeavenlySkiTracker/1.0 (Android)"
        val cacheDir = File(context.cacheDir, "osmdroid")
        cacheDir.mkdirs()
        cfg.osmdroidBasePath = cacheDir
        val tileCache = File(cacheDir, "tiles")
        // Purge any legacy CartoVoyager tiles from earlier installs
        File(tileCache, "CartoVoyager").deleteRecursively()
        cfg.osmdroidTileCache = tileCache
        true
    }

    val overlay = remember {
        HeavenlySkiOsmOverlay(
            onTapFeature = onSelectFeature,
            onLongPressGeo = onLongPressLatLon
        )
    }

    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var lastAppliedFocusNonce by remember { mutableLongStateOf(-1L) }
    var lastAppliedTileStyle by remember { mutableStateOf<OsmTileStyle?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            mapViewRef?.onPause()
            mapViewRef?.onDetach()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            MapView(ctx).apply {
                setMultiTouchControls(true)
                isTilesScaledToDpi = true
                minZoomLevel = 12.0
                maxZoomLevel = 18.5
                controller.setZoom(14.0)
                controller.setCenter(GeoPoint(dataset.resortId.centerLat, dataset.resortId.centerLon))
                overlays.add(overlay)
                onResume()
                mapViewRef = this
            }
        },
        update = { mapView ->
            if (lastAppliedTileStyle != tileStyle) {
                lastAppliedTileStyle = tileStyle
                val src = when (tileStyle) {
                    OsmTileStyle.ESRI_TOPO -> ESRI_TOPO_SOURCE
                    OsmTileStyle.OSM_STANDARD -> TileSourceFactory.MAPNIK
                    OsmTileStyle.OPEN_TOPO -> OPENTOPO_SOURCE
                    OsmTileStyle.SATELLITE -> ESRI_SATELLITE_SOURCE
                }
                mapView.setTileSource(src)
            }

            overlay.updateState(
                dataset = dataset,
                overlayMode = overlayMode,
                currentPoint = currentPoint,
                visibleTracks = visibleTracks,
                selectedFeature = selectedFeature,
                isDemoMode = isDemoMode
            )

            if (focusTarget != null && focusTarget.nonce != lastAppliedFocusNonce) {
                lastAppliedFocusNonce = focusTarget.nonce
                mapView.controller.animateTo(
                    GeoPoint(focusTarget.lat, focusTarget.lon),
                    focusTarget.zoomOsm,
                    550L
                )
            }

            mapView.invalidate()
        }
    )
}

private class HeavenlySkiOsmOverlay(
    private val onTapFeature: (SelectedFeature?) -> Unit,
    private val onLongPressGeo: (Double, Double) -> Unit
) : Overlay() {

    private var dataset: ResortDataset? = null
    private var overlayMode: OverlayMode = OverlayMode.ALL_STATUS
    private var currentPoint: TrackPoint? = null
    private var visibleTracks: List<RenderTrack> = emptyList()
    private var selectedFeature: SelectedFeature? = null
    private var isDemoMode: Boolean = false

    private val trailCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val groomedHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xCC00E5FF.toInt()
    }
    private val trailCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val closedDashEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
    private val groomedDashEffect = DashPathEffect(floatArrayOf(14f, 8f), 0f)
    private val corduroyCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xE6FFFFFF.toInt()
        strokeWidth = 2.5f
        pathEffect = groomedDashEffect
    }
    private val liftOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xCC0A192F.toInt()
    }
    private val liftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFFFD60A.toInt()
    }
    private val trackShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0x99000000.toInt()
        strokeWidth = 11f
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFFFA726.toInt()
        strokeWidth = 6.5f
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = 25f
    }
    private val lodgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE61E293B.toInt()
        style = Paint.Style.FILL
    }
    private val lodgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF8FAFC.toInt()
        textSize = 23f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    fun updateState(
        dataset: ResortDataset,
        overlayMode: OverlayMode,
        currentPoint: TrackPoint?,
        visibleTracks: List<RenderTrack>,
        selectedFeature: SelectedFeature?,
        isDemoMode: Boolean
    ) {
        this.dataset = dataset
        this.overlayMode = overlayMode
        this.currentPoint = currentPoint
        this.visibleTracks = visibleTracks
        this.selectedFeature = selectedFeature
        this.isDemoMode = isDemoMode
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val ds = dataset ?: return
        val proj = mapView.projection
        val zoom = mapView.zoomLevelDouble
        val selectedTrailId = (selectedFeature as? SelectedFeature.Trail)?.trail?.id
        val selectedLiftId = (selectedFeature as? SelectedFeature.Lift)?.lift?.id

        val widthScale = ((zoom - 12.0) * 0.45 + 0.8).toFloat().coerceIn(0.75f, 2.2f)
        val tmpPt = Point()

        fun buildGeoPath(coords: List<Pair<Double, Double>>): Path {
            val path = Path()
            coords.forEachIndexed { idx, (lat, lon) ->
                proj.toPixels(GeoPoint(lat, lon), tmpPt)
                if (idx == 0) path.moveTo(tmpPt.x.toFloat(), tmpPt.y.toFloat())
                else path.lineTo(tmpPt.x.toFloat(), tmpPt.y.toFloat())
            }
            return path
        }

        val placedLabelRects = mutableListOf<RectF>()
        fun tryReserveRect(rect: RectF): Boolean {
            for (r in placedLabelRects) {
                if (RectF.intersects(r, rect)) return false
            }
            placedLabelRects.add(rect)
            return true
        }

        // 1. Draw Ski Trails (Closed first, then Open, then Groomed, then Selected on top)
        if (overlayMode != OverlayMode.LIFTS_ONLY) {
            val sortedTrails = ds.trails.sortedBy {
                when {
                    it.id == selectedTrailId -> 4
                    it.isOpen && it.isGroomed -> 3
                    it.isOpen -> 2
                    else -> 1
                }
            }

            for (trail in sortedTrails) {
                if (trail.coords.size < 2) continue
                val isSelected = trail.id == selectedTrailId
                if (overlayMode == OverlayMode.OPEN_AND_GROOMED && !trail.isOpen && !isSelected) continue

                val path = buildGeoPath(trail.coords)
                val coreW = 4.5f * widthScale

                when {
                    isSelected -> {
                        highlightPaint.strokeWidth = coreW + 10f
                        canvas.drawPath(path, highlightPaint)
                        trailCorePaint.pathEffect = null
                        trailCorePaint.color = SkiColors.forDifficultyAndroidInt(trail.difficulty)
                        trailCorePaint.strokeWidth = coreW + 2f
                        canvas.drawPath(path, trailCorePaint)
                    }
                    trail.isOpen && trail.isGroomed -> {
                        // Groomed & Open: vivid cyan corduroy outer glow + difficulty stroke + white dashed corduroy core!
                        groomedHaloPaint.strokeWidth = coreW + 9f
                        canvas.drawPath(path, groomedHaloPaint)
                        trailCorePaint.pathEffect = null
                        trailCorePaint.color = SkiColors.forDifficultyAndroidInt(trail.difficulty)
                        trailCorePaint.strokeWidth = coreW + 1f
                        canvas.drawPath(path, trailCorePaint)
                        canvas.drawPath(path, corduroyCenterPaint)
                    }
                    trail.isOpen -> {
                        trailCasingPaint.strokeWidth = coreW + 4.5f
                        canvas.drawPath(path, trailCasingPaint)
                        trailCorePaint.pathEffect = null
                        trailCorePaint.color = SkiColors.forDifficultyAndroidInt(trail.difficulty)
                        trailCorePaint.strokeWidth = coreW
                        canvas.drawPath(path, trailCorePaint)
                    }
                    else -> {
                        // Closed: muted translucent red-gray dashed line
                        trailCorePaint.pathEffect = closedDashEffect
                        trailCorePaint.color = 0xAAEF4444.toInt()
                        trailCorePaint.strokeWidth = coreW * 0.78f
                        canvas.drawPath(path, trailCorePaint)
                    }
                }
            }
        }

        // 2. Draw Lifts (thick status cables + tower cross-ticks + terminal dots)
        for (lift in ds.lifts) {
            if (lift.coords.size < 2) continue
            val isSelected = lift.id == selectedLiftId
            val path = buildGeoPath(lift.coords)
            val statusColor = SkiColors.forLiftStatusAndroidInt(lift.status)
            val liftW = 5.2f * widthScale

            if (isSelected) {
                highlightPaint.strokeWidth = liftW + 10f
                canvas.drawPath(path, highlightPaint)
            } else {
                liftOutlinePaint.strokeWidth = liftW + 4.5f
                canvas.drawPath(path, liftOutlinePaint)
            }

            liftPaint.color = statusColor
            liftPaint.strokeWidth = liftW
            liftPaint.pathEffect = if (lift.status == LiftStatus.CLOSED) closedDashEffect else null
            canvas.drawPath(path, liftPaint)

            // Draw start/end terminal circles
            val startPx = proj.toPixels(GeoPoint(lift.coords.first().first, lift.coords.first().second), null)
            val endPx = proj.toPixels(GeoPoint(lift.coords.last().first, lift.coords.last().second), null)
            val termR = liftW * 1.15f
            pillPaint.color = Color.WHITE
            canvas.drawCircle(startPx.x.toFloat(), startPx.y.toFloat(), termR, pillPaint)
            canvas.drawCircle(endPx.x.toFloat(), endPx.y.toFloat(), termR, pillPaint)
            pillPaint.color = statusColor
            canvas.drawCircle(startPx.x.toFloat(), startPx.y.toFloat(), termR * 0.68f, pillPaint)
            canvas.drawCircle(endPx.x.toFloat(), endPx.y.toFloat(), termR * 0.68f, pillPaint)
        }

        // 3. Draw Lift Labels (high priority so lift statuses are immediately clear)
        if (zoom >= 13.3) {
            for (lift in ds.lifts) {
                val isMajor = lift.type in listOf("gondola", "tram", "six", "quad")
                if (!isMajor && zoom < 15.2) continue
                val px = proj.toPixels(GeoPoint(lift.centerLat, lift.centerLon), null)
                val waitTag = lift.waitMinutes?.takeIf { it > 0 }?.let { " ${it}m" } ?: ""
                val statusTag = when (lift.status) {
                    LiftStatus.OPEN -> "OPEN$waitTag"
                    LiftStatus.SCHEDULED -> "SCHED"
                    LiftStatus.ON_HOLD -> "HOLD"
                    LiftStatus.CLOSED -> "CLOSED"
                    LiftStatus.UNKNOWN -> "?"
                }
                val label = "${lift.officialName} · $statusTag"
                labelTextPaint.textSize = if (zoom >= 15.0) 26f else 22f
                val tw = labelTextPaint.measureText(label)
                val padX = 12f
                val dotR = 7f
                val w = tw + dotR * 2 + padX * 2.4f
                val h = labelTextPaint.textSize + 14f
                val rect = RectF(px.x - w / 2f, px.y - h / 2f, px.x + w / 2f, px.y + h / 2f)
                val paddedCheck = RectF(rect.left - 4f, rect.top - 4f, rect.right + 4f, rect.bottom + 4f)
                if (lift.id == selectedLiftId || tryReserveRect(paddedCheck)) {
                    pillPaint.color = 0xE60A192F.toInt()
                    canvas.drawRoundRect(rect, 14f, 14f, pillPaint)
                    pillStrokePaint.color = SkiColors.forLiftStatusAndroidInt(lift.status)
                    canvas.drawRoundRect(rect, 14f, 14f, pillStrokePaint)
                    pillPaint.color = SkiColors.forLiftStatusAndroidInt(lift.status)
                    canvas.drawCircle(rect.left + padX + dotR, rect.centerY(), dotR, pillPaint)
                    canvas.drawText(label, rect.left + padX + dotR * 2 + 6f, rect.centerY() + labelTextPaint.textSize * 0.34f, labelTextPaint)
                }
            }
        }

        // 4. Draw Trail Labels (zoom-dependent, collision-free, Groomed ★ runs prioritized!)
        if (zoom >= 14.3 && overlayMode != OverlayMode.LIFTS_ONLY) {
            val labelCandidates = ds.trails.sortedByDescending {
                (if (it.id == selectedTrailId) 100 else 0) +
                    (if (it.isOpen && it.isGroomed) 50 else 0) +
                    (if (it.isOpen) 20 else 0)
            }
            for (trail in labelCandidates) {
                if (overlayMode == OverlayMode.OPEN_AND_GROOMED && !trail.isOpen && trail.id != selectedTrailId) continue
                if (!trail.isOpen && zoom < 15.4 && trail.id != selectedTrailId) continue

                val px = proj.toPixels(GeoPoint(trail.labelLat, trail.labelLon), null)
                val prefix = when {
                    trail.isOpen && trail.isGroomed -> "★ ${trail.difficulty.symbol} "
                    trail.isOpen -> "${trail.difficulty.symbol} "
                    else -> "✕ "
                }
                val label = prefix + (trail.officialName ?: trail.displayName)
                labelTextPaint.textSize = if (zoom >= 15.6) 24f else 21f
                val tw = labelTextPaint.measureText(label)
                val w = tw + 18f
                val h = labelTextPaint.textSize + 10f
                val rect = RectF(px.x - w / 2f, px.y - h / 2f, px.x + w / 2f, px.y + h / 2f)
                val paddedCheck = RectF(rect.left - 6f, rect.top - 6f, rect.right + 6f, rect.bottom + 6f)
                if (trail.id == selectedTrailId || tryReserveRect(paddedCheck)) {
                    pillPaint.color = when {
                        trail.isOpen && trail.isGroomed -> 0xE60B3B49.toInt()
                        trail.isOpen -> 0xD9112240.toInt()
                        else -> 0xBF451A1A.toInt()
                    }
                    canvas.drawRoundRect(rect, 10f, 10f, pillPaint)
                    pillStrokePaint.color = when {
                        trail.isOpen && trail.isGroomed -> 0xFF00E5FF.toInt()
                        trail.isOpen -> SkiColors.forDifficultyAndroidInt(trail.difficulty)
                        else -> 0xAAEF4444.toInt()
                    }
                    canvas.drawRoundRect(rect, 10f, 10f, pillStrokePaint)
                    canvas.drawText(label, rect.left + 9f, rect.centerY() + labelTextPaint.textSize * 0.34f, labelTextPaint)
                }
            }
        }

        // 5. Draw Lodge Elevation Badges
        if (zoom >= 13.6) {
            for (lodge in ds.lodges) {
                val px = proj.toPixels(GeoPoint(lodge.lat, lodge.lon), null)
                val label = "⌂ ${lodge.name} (${lodge.elevFt}')"
                val tw = lodgeTextPaint.measureText(label)
                val rect = RectF(px.x - tw / 2f - 10f, px.y - 16f, px.x + tw / 2f + 10f, px.y + 16f)
                if (tryReserveRect(rect)) {
                    canvas.drawRoundRect(rect, 10f, 10f, lodgeBgPaint)
                    canvas.drawText(label, rect.left + 10f, rect.centerY() + 8f, lodgeTextPaint)
                }
            }
        }

        // 6. Recorded GPS Ski Tracks (multi-day color-coded)
        for (track in visibleTracks) {
            if (track.points.size < 2) continue
            val tPath = Path()
            track.points.forEachIndexed { idx, pt ->
                proj.toPixels(GeoPoint(pt.lat, pt.lon), tmpPt)
                if (idx == 0) tPath.moveTo(tmpPt.x.toFloat(), tmpPt.y.toFloat())
                else tPath.lineTo(tmpPt.x.toFloat(), tmpPt.y.toFloat())
            }
            trackShadowPaint.strokeWidth = if (track.isToday) 11f else 8.5f
            trackPaint.strokeWidth = if (track.isToday) 6.5f else 5f
            trackPaint.color = track.colorArgb.toInt()
            trackPaint.alpha = if (track.isToday) 245 else 205
            canvas.drawPath(tPath, trackShadowPaint)
            canvas.drawPath(tPath, trackPaint)
        }

        // 7. Live User GPS Dot (large, DPI-scaled for goggle visibility) + Accuracy Circle + Compass Cone
        currentPoint?.let { pt ->
            val px = proj.toPixels(GeoPoint(pt.lat, pt.lon), null)
            val cx = px.x.toFloat()
            val cy = px.y.toFloat()
            val dp = mapView.resources.displayMetrics.density

            // Accuracy circle
            val metersPerPixel = proj.metersToEquatorPixels(1f).coerceAtLeast(0.01f)
            val accR = (pt.accuracyMeters * metersPerPixel).coerceIn(26f * dp, 72f * dp)
            pillPaint.color = 0x330EA5E9
            canvas.drawCircle(cx, cy, accR, pillPaint)

            // Heading cone (true geographic north-up on OSM map)
            val rad = Math.toRadians(pt.bearingDeg.toDouble() - 90.0)
            val spread = Math.toRadians(30.0)
            val coneLen = 46f * dp
            val cone = Path().apply {
                moveTo(cx, cy)
                lineTo(cx + (cos(rad - spread) * coneLen).toFloat(), cy + (sin(rad - spread) * coneLen).toFloat())
                lineTo(cx + (cos(rad + spread) * coneLen).toFloat(), cy + (sin(rad + spread) * coneLen).toFloat())
                close()
            }
            pillPaint.color = 0x770EA5E9
            canvas.drawPath(cone, pillPaint)

            pillPaint.color = 0x73000000
            canvas.drawCircle(cx, cy, 19f * dp, pillPaint)
            pillPaint.color = Color.WHITE
            canvas.drawCircle(cx, cy, 16.5f * dp, pillPaint)
            pillPaint.color = 0xFF0EA5E9.toInt()
            canvas.drawCircle(cx, cy, 12f * dp, pillPaint)
            pillPaint.color = 0xBFFFFFFF.toInt()
            canvas.drawCircle(cx - 3.5f * dp, cy - 3.5f * dp, 3.5f * dp, pillPaint)
        }
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        val ds = dataset ?: return false
        val proj = mapView.projection
        val tx = e.x
        val ty = e.y
        var bestDist = 42f
        var hit: SelectedFeature? = null

        val pA = Point()
        val pB = Point()

        for (lift in ds.lifts) {
            if (lift.coords.size < 2) continue
            for (i in 0 until lift.coords.size - 1) {
                proj.toPixels(GeoPoint(lift.coords[i].first, lift.coords[i].second), pA)
                proj.toPixels(GeoPoint(lift.coords[i + 1].first, lift.coords[i + 1].second), pB)
                val d = ThinPlateSpline.distancePointToSegment2D(tx, ty, pA.x.toFloat(), pA.y.toFloat(), pB.x.toFloat(), pB.y.toFloat())
                if (d < bestDist) {
                    bestDist = d
                    hit = SelectedFeature.Lift(lift)
                }
            }
        }

        if (overlayMode != OverlayMode.LIFTS_ONLY) {
            for (trail in ds.trails) {
                if (trail.coords.size < 2) continue
                if (overlayMode == OverlayMode.OPEN_AND_GROOMED && !trail.isOpen) continue
                for (i in 0 until trail.coords.size - 1) {
                    proj.toPixels(GeoPoint(trail.coords[i].first, trail.coords[i].second), pA)
                    proj.toPixels(GeoPoint(trail.coords[i + 1].first, trail.coords[i + 1].second), pB)
                    val d = ThinPlateSpline.distancePointToSegment2D(tx, ty, pA.x.toFloat(), pA.y.toFloat(), pB.x.toFloat(), pB.y.toFloat())
                    if (d < bestDist) {
                        bestDist = d
                        hit = SelectedFeature.Trail(trail)
                    }
                }
            }
        }

        onTapFeature(hit)
        return hit != null
    }

    override fun onLongPress(e: MotionEvent, mapView: MapView): Boolean {
        if (!isDemoMode) return false
        val geo = mapView.projection.fromPixels(e.x.toInt(), e.y.toInt())
        onLongPressGeo(geo.latitude, geo.longitude)
        return true
    }
}
