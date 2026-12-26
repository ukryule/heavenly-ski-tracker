package com.heavenly.skitracker.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.heavenly.skitracker.data.*
import com.heavenly.skitracker.geo.RunAnnouncerEngine
import com.heavenly.skitracker.geo.ThinPlateSpline
import com.heavenly.skitracker.service.LiveGpsReading
import com.heavenly.skitracker.service.SkiSessionManager
import com.heavenly.skitracker.service.SkiTrackingService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

data class NearestContext(
    val label: String,
    val isLift: Boolean,
    val statusText: String,
    val isOpen: Boolean,
    val isGroomed: Boolean,
    val distanceMeters: Int
)

data class SessionStats(
    val isRecording: Boolean = true,
    val verticalDropFt: Int = 0,
    val distanceMiles: Double = 0.0,
    val maxSpeedMph: Float = 0f,
    val currentSpeedMph: Float = 0f,
    val currentElevFt: Int = 0
)

data class SkiUiState(
    val isLoading: Boolean = true,
    val isRefreshingStatus: Boolean = false,
    val statusError: String? = null,
    val activeResort: ResortId = ResortId.HEAVENLY,
    val dataset: ResortDataset? = null,
    val mapMode: MapMode = MapMode.OFFICIAL_MAP,
    val overlayMode: OverlayMode = OverlayMode.ALL_STATUS,
    val osmTileStyle: OsmTileStyle = OsmTileStyle.ESRI_TOPO,
    val currentPoint: TrackPoint? = null,
    val detectedNearbyResort: ResortId? = null,
    val containingResort: ResortId? = null,
    val isOutsideActiveResort: Boolean = false,
    val savedDays: List<SkiDayTrack> = emptyList(),
    val visibleTracks: List<RenderTrack> = emptyList(),
    val showTracksOnMap: Boolean = true,
    val hiddenTrackKeys: Set<String> = emptySet(),
    val allowDemoWhenAway: Boolean = true,
    val stats: SessionStats = SessionStats(isRecording = true),
    val nearestContext: NearestContext? = null,
    val selectedFeature: SelectedFeature? = null,
    val focusTarget: FocusTarget? = null,
    val isDemoMode: Boolean = false,
    val isDemoPlaying: Boolean = false,
    val followUser: Boolean = false,
    val showStatusSheet: Boolean = false,
    val showMenuSheet: Boolean = false,
    val showLegendDialog: Boolean = false,
    val hasLocationPermission: Boolean = false,
    val voiceAnnouncementsEnabled: Boolean = true,
    val lastAnnouncementBanner: String? = null
)

class SkiViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = HeavenlyRepository(application.applicationContext)
    private val loadedDatasets = mutableMapOf<ResortId, ResortDataset>()
    private val demoAnnouncer = RunAnnouncerEngine()
    private var demoJob: Job? = null
    private var bannerClearJob: Job? = null
    private var demoIndex = 0
    private var demoTrack = emptyList<TrackPoint>()
    private var demoLastElevFt: Int? = null
    private var demoLastLatLon: Pair<Double, Double>? = null
    private var lastShownAnnouncementTs = 0L
    private var userManuallySelectedResort = false
    private var lastAutoSelectedResort: ResortId? = null

    private val _uiState = MutableStateFlow(SkiUiState())
    val uiState: StateFlow<SkiUiState> = _uiState.asStateFlow()

    init {
        loadInitialData()
        observeLiveSession()
    }

    private fun loadInitialData() {
        viewModelScope.launch {
            SkiSessionManager.ensureInitialized(getApplication())
            val startResort = SkiSessionManager.getLastSelectedResort()
            val ds = repository.loadBundledDataset(startResort)
            loadedDatasets[startResort] = ds
            SkiSessionManager.registerDataset(ds)

            // Preload the other resort in background for instant switching & auto-detect
            launch {
                for (other in ResortId.entries) {
                    if (other != startResort) {
                        runCatching {
                            val otherDs = repository.loadBundledDataset(other)
                            loadedDatasets[other] = otherDs
                            SkiSessionManager.registerDataset(otherDs)
                        }
                    }
                }
            }

            val snap = SkiSessionManager.state.value
            _uiState.update {
                it.copy(
                    isLoading = false,
                    activeResort = startResort,
                    dataset = ds,
                    savedDays = snap.savedDays,
                    showTracksOnMap = snap.showTracksOnMap,
                    hiddenTrackKeys = snap.hiddenTrackKeys,
                    allowDemoWhenAway = snap.allowDemoWhenAway,
                    voiceAnnouncementsEnabled = snap.voiceAnnouncementsEnabled,
                    stats = if (!it.isDemoMode) snap.stats else it.stats,
                    visibleTracks = computeVisibleTracks(
                        activeResort = startResort,
                        savedDays = snap.savedDays,
                        showTracks = snap.showTracksOnMap,
                        hiddenKeys = snap.hiddenTrackKeys,
                        isDemo = false,
                        demoPoints = emptyList()
                    )
                )
            }
            refreshLiveStatus()
        }
    }

    private fun observeLiveSession() {
        viewModelScope.launch {
            SkiSessionManager.state.collect { snap ->
                // Auto-select resort when GPS is near one (unless user explicitly switched away in this session)
                val nearby = snap.detectedNearbyResort
                if (nearby != null && nearby != _uiState.value.activeResort) {
                    val shouldAutoSwitch = !userManuallySelectedResort ||
                        (snap.containingResort != null && snap.containingResort != lastAutoSelectedResort)
                    if (shouldAutoSwitch) {
                        lastAutoSelectedResort = nearby
                        switchToResortInternal(nearby, isManual = false)
                    }
                }

                // Exit Demo mode automatically if physically on ANY supported mountain OR user disabled Demo
                if ((snap.containingResort != null || !snap.allowDemoWhenAway) && _uiState.value.isDemoMode) {
                    stopDemoInternal()
                }

                val isDemo = _uiState.value.isDemoMode
                val active = _uiState.value.activeResort
                if (!isDemo) {
                    snap.lastAnnouncement?.let { (text, ts) ->
                        if (ts > lastShownAnnouncementTs) {
                            lastShownAnnouncementTs = ts
                            showAnnouncementBanner(text)
                        }
                    }

                    val onActiveResort = snap.containingResort == active
                    val activeDayStats = snap.savedDays
                        .firstOrNull { it.resortId == active && it.dateIso == SkiSessionManager.todayDateIso() }
                    val displayStats = snap.stats.copy(
                        verticalDropFt = activeDayStats?.verticalDropFt ?: if (onActiveResort) snap.stats.verticalDropFt else 0,
                        distanceMiles = activeDayStats?.distanceMiles ?: if (onActiveResort) snap.stats.distanceMiles else 0.0,
                        maxSpeedMph = activeDayStats?.maxSpeedMph ?: snap.stats.maxSpeedMph
                    )

                    _uiState.update { st ->
                        val pt = snap.currentPoint
                        val maybeFocus = if (st.followUser && pt != null && onActiveResort) {
                            FocusTarget(
                                lat = pt.lat,
                                lon = pt.lon,
                                u = pt.u,
                                v = pt.v,
                                zoomOfficial = 3.2f,
                                zoomOsm = 15.8
                            )
                        } else st.focusTarget

                        st.copy(
                            currentPoint = pt,
                            detectedNearbyResort = snap.detectedNearbyResort,
                            containingResort = snap.containingResort,
                            isOutsideActiveResort = !onActiveResort,
                            savedDays = snap.savedDays,
                            showTracksOnMap = snap.showTracksOnMap,
                            hiddenTrackKeys = snap.hiddenTrackKeys,
                            allowDemoWhenAway = snap.allowDemoWhenAway,
                            visibleTracks = computeVisibleTracks(
                                activeResort = active,
                                savedDays = snap.savedDays,
                                showTracks = snap.showTracksOnMap,
                                hiddenKeys = snap.hiddenTrackKeys,
                                isDemo = false,
                                demoPoints = emptyList()
                            ),
                            stats = displayStats,
                            nearestContext = if (onActiveResort) snap.nearestContext else null,
                            voiceAnnouncementsEnabled = snap.voiceAnnouncementsEnabled,
                            focusTarget = maybeFocus
                        )
                    }
                } else {
                    _uiState.update { st ->
                        st.copy(
                            detectedNearbyResort = snap.detectedNearbyResort,
                            containingResort = snap.containingResort,
                            savedDays = snap.savedDays,
                            showTracksOnMap = snap.showTracksOnMap,
                            hiddenTrackKeys = snap.hiddenTrackKeys,
                            allowDemoWhenAway = snap.allowDemoWhenAway,
                            visibleTracks = computeVisibleTracks(
                                activeResort = active,
                                savedDays = snap.savedDays,
                                showTracks = snap.showTracksOnMap,
                                hiddenKeys = snap.hiddenTrackKeys,
                                isDemo = true,
                                demoPoints = demoTrack
                            ),
                            voiceAnnouncementsEnabled = snap.voiceAnnouncementsEnabled
                        )
                    }
                }
            }
        }
    }

    fun selectResort(resort: ResortId) {
        if (resort == _uiState.value.activeResort) return
        userManuallySelectedResort = true
        switchToResortInternal(resort, isManual = true)
    }

    private fun switchToResortInternal(resort: ResortId, isManual: Boolean) {
        viewModelScope.launch {
            if (_uiState.value.isDemoMode) {
                stopDemoInternal()
            }
            val ds = loadedDatasets[resort] ?: repository.loadBundledDataset(resort).also {
                loadedDatasets[resort] = it
                SkiSessionManager.registerDataset(it)
            }
            if (isManual) {
                SkiSessionManager.saveLastSelectedResort(resort)
            }
            val snap = SkiSessionManager.state.value
            val onActive = snap.containingResort == resort
            _uiState.update { st ->
                st.copy(
                    activeResort = resort,
                    dataset = ds,
                    selectedFeature = null,
                    statusError = null,
                    isOutsideActiveResort = !onActive,
                    nearestContext = if (onActive) snap.nearestContext else null,
                    visibleTracks = computeVisibleTracks(
                        activeResort = resort,
                        savedDays = snap.savedDays,
                        showTracks = snap.showTracksOnMap,
                        hiddenKeys = snap.hiddenTrackKeys,
                        isDemo = false,
                        demoPoints = emptyList()
                    ),
                    focusTarget = FocusTarget(
                        lat = resort.centerLat,
                        lon = resort.centerLon,
                        u = 0.5f,
                        v = 0.5f,
                        zoomOfficial = 1.15f,
                        zoomOsm = 14.0
                    )
                )
            }
            refreshLiveStatus()
        }
    }

    fun refreshLiveStatus() {
        val current = _uiState.value.dataset ?: return
        if (_uiState.value.isRefreshingStatus) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingStatus = true, statusError = null) }
            val result = repository.fetchLiveStatus(current)
            result.onSuccess { updated ->
                loadedDatasets[updated.resortId] = updated
                SkiSessionManager.registerDataset(updated)
                if (_uiState.value.activeResort == updated.resortId) {
                    val refreshedSelection = when (val sel = _uiState.value.selectedFeature) {
                        is SelectedFeature.Lift -> updated.lifts.find { it.id == sel.lift.id }?.let { SelectedFeature.Lift(it) }
                        is SelectedFeature.Trail -> updated.trails.find { it.id == sel.trail.id }?.let { SelectedFeature.Trail(it) }
                        null -> null
                    }
                    _uiState.update {
                        it.copy(
                            dataset = updated,
                            selectedFeature = refreshedSelection,
                            isRefreshingStatus = false,
                            statusError = null
                        )
                    }
                } else {
                    _uiState.update { it.copy(isRefreshingStatus = false) }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isRefreshingStatus = false,
                        statusError = "Offline/cached status (${err.message ?: "network error"})"
                    )
                }
            }
        }
    }

    fun onLocationPermissionResult(granted: Boolean) {
        _uiState.update { it.copy(hasLocationPermission = granted) }
        if (granted) {
            SkiTrackingService.start(getApplication())
        }
    }

    fun setMapMode(mode: MapMode) = _uiState.update { it.copy(mapMode = mode) }

    fun cycleOverlayMode() {
        val modes = OverlayMode.entries
        val next = modes[(_uiState.value.overlayMode.ordinal + 1) % modes.size]
        _uiState.update { it.copy(overlayMode = next) }
    }

    fun cycleOsmTileStyle() {
        val styles = OsmTileStyle.entries
        val next = styles[(_uiState.value.osmTileStyle.ordinal + 1) % styles.size]
        _uiState.update { it.copy(osmTileStyle = next) }
    }

    fun setShowStatusSheet(show: Boolean) = _uiState.update { it.copy(showStatusSheet = show) }
    fun setShowMenuSheet(show: Boolean) = _uiState.update { it.copy(showMenuSheet = show) }
    fun setShowLegendDialog(show: Boolean) = _uiState.update { it.copy(showLegendDialog = show) }

    fun setShowTracksOnMap(show: Boolean) = SkiSessionManager.setShowTracksOnMap(show)
    fun setTrackDayVisible(key: String, visible: Boolean) = SkiSessionManager.setTrackDayVisible(key, visible)
    fun showAllTrackDays() = SkiSessionManager.showAllTrackDays()
    fun showOnlyTodayTracks() = SkiSessionManager.showOnlyTodayTracks()
    fun deleteTrackDay(key: String) = SkiSessionManager.deleteTrackDay(key)

    fun setAllowDemoWhenAway(allow: Boolean) {
        SkiSessionManager.setAllowDemoWhenAway(allow)
        if (!allow && _uiState.value.isDemoMode) {
            stopDemoInternal()
        }
    }

    fun toggleVoiceAnnouncements() {
        val next = !_uiState.value.voiceAnnouncementsEnabled
        SkiSessionManager.setVoiceEnabled(next, announceFeedback = true)
        _uiState.update { it.copy(voiceAnnouncementsEnabled = next) }
    }

    fun selectFeature(feature: SelectedFeature?, focusOnMap: Boolean = false) {
        val focus = if (focusOnMap && feature != null) {
            when (feature) {
                is SelectedFeature.Lift -> FocusTarget(
                    lat = feature.lift.centerLat,
                    lon = feature.lift.centerLon,
                    u = feature.lift.centerU,
                    v = feature.lift.centerV,
                    zoomOfficial = 3.2f,
                    zoomOsm = 15.6
                )
                is SelectedFeature.Trail -> FocusTarget(
                    lat = feature.trail.labelLat,
                    lon = feature.trail.labelLon,
                    u = feature.trail.labelU,
                    v = feature.trail.labelV,
                    zoomOfficial = 3.4f,
                    zoomOsm = 16.0
                )
            }
        } else _uiState.value.focusTarget

        _uiState.update {
            it.copy(
                selectedFeature = feature,
                focusTarget = focus,
                followUser = if (focusOnMap) false else it.followUser
            )
        }
    }

    fun centerOnUser() {
        val st = _uiState.value
        val pt = st.currentPoint
        if (pt != null && !st.isOutsideActiveResort) {
            _uiState.update {
                it.copy(
                    followUser = true,
                    focusTarget = FocusTarget(
                        lat = pt.lat,
                        lon = pt.lon,
                        u = pt.u,
                        v = pt.v,
                        zoomOfficial = 3.5f,
                        zoomOsm = 16.0
                    )
                )
            }
        } else {
            val r = st.activeResort
            _uiState.update {
                it.copy(
                    focusTarget = FocusTarget(
                        lat = r.centerLat,
                        lon = r.centerLon,
                        u = 0.50f,
                        v = 0.45f,
                        zoomOfficial = 1.4f,
                        zoomOsm = 14.0
                    )
                )
            }
        }
    }

    fun toggleRecording() {
        val nowRecording = !_uiState.value.stats.isRecording
        if (_uiState.value.isDemoMode) {
            _uiState.update { it.copy(stats = it.stats.copy(isRecording = nowRecording)) }
        } else {
            if (nowRecording && _uiState.value.hasLocationPermission) {
                SkiTrackingService.start(getApplication())
            }
            SkiSessionManager.setRecording(nowRecording)
        }
    }

    fun toggleDemoMode() {
        val st = _uiState.value
        if (st.containingResort != null || !st.allowDemoWhenAway) return
        if (!st.isDemoMode) {
            demoAnnouncer.reset()
            demoIndex = 0
            demoTrack = emptyList()
            demoLastElevFt = null
            demoLastLatLon = null
            _uiState.update {
                it.copy(
                    isDemoMode = true,
                    isDemoPlaying = true,
                    isOutsideActiveResort = false,
                    stats = SessionStats(isRecording = true),
                    followUser = true,
                    lastAnnouncementBanner = null,
                    visibleTracks = emptyList()
                )
            }
            startDemoLoop()
        } else {
            stopDemoInternal()
        }
    }

    private fun stopDemoInternal() {
        demoJob?.cancel()
        demoJob = null
        demoTrack = emptyList()
        val snap = SkiSessionManager.state.value
        val active = _uiState.value.activeResort
        val onActive = snap.containingResort == active
        _uiState.update {
            it.copy(
                isDemoMode = false,
                isDemoPlaying = false,
                currentPoint = snap.currentPoint,
                isOutsideActiveResort = !onActive,
                stats = snap.stats,
                nearestContext = if (onActive) snap.nearestContext else null,
                lastAnnouncementBanner = null,
                visibleTracks = computeVisibleTracks(
                    activeResort = active,
                    savedDays = snap.savedDays,
                    showTracks = snap.showTracksOnMap,
                    hiddenKeys = snap.hiddenTrackKeys,
                    isDemo = false,
                    demoPoints = emptyList()
                )
            )
        }
    }

    fun toggleDemoPlayPause() {
        if (!_uiState.value.isDemoMode) return
        val next = !_uiState.value.isDemoPlaying
        _uiState.update { it.copy(isDemoPlaying = next) }
        if (next) startDemoLoop() else demoJob?.cancel()
    }

    fun teleportDemoToUv(u: Float, v: Float) {
        if (!_uiState.value.isDemoMode) return
        val spline = SkiSessionManager.getSpline(_uiState.value.activeResort) ?: return
        val (lat, lon) = spline.uvToLatLon(u, v)
        teleportDemoToLatLon(lat, lon)
    }

    fun teleportDemoToLatLon(lat: Double, lon: Double) {
        if (!_uiState.value.isDemoMode) return
        demoJob?.cancel()
        _uiState.update { it.copy(isDemoPlaying = false) }
        val approxElev = estimateElevationFt(lat, lon)
        ingestDemoReading(
            LiveGpsReading(
                lat = lat,
                lon = lon,
                altitudeFeet = approxElev,
                speedMph = 18.5f,
                bearingDeg = 210f,
                accuracyMeters = 6f,
                timestampMs = System.currentTimeMillis()
            ),
            bypassDebounce = true
        )
    }

    private fun startDemoLoop() {
        demoJob?.cancel()
        val route = _uiState.value.dataset?.demoRoute ?: return
        if (route.isEmpty()) return
        demoJob = viewModelScope.launch {
            while (_uiState.value.isDemoMode && _uiState.value.isDemoPlaying) {
                val cur = route[demoIndex % route.size]
                val nxt = route[(demoIndex + 1) % route.size]
                val bearing = computeBearing(cur.lat, cur.lon, nxt.lat, nxt.lon)
                ingestDemoReading(
                    LiveGpsReading(
                        lat = cur.lat,
                        lon = cur.lon,
                        altitudeFeet = cur.elevFt,
                        speedMph = cur.speedMph,
                        bearingDeg = bearing,
                        accuracyMeters = 5f,
                        timestampMs = System.currentTimeMillis()
                    ),
                    bypassDebounce = false
                )
                demoIndex = (demoIndex + 1) % route.size
                delay(450L)
            }
        }
    }

    private fun ingestDemoReading(reading: LiveGpsReading, bypassDebounce: Boolean) {
        val active = _uiState.value.activeResort
        val spline = SkiSessionManager.getSpline(active) ?: return
        val (u, v) = spline.latLonToUv(reading.lat, reading.lon)
        val pt = TrackPoint(
            lat = reading.lat,
            lon = reading.lon,
            u = u,
            v = v,
            elevFt = reading.altitudeFeet,
            speedMph = reading.speedMph,
            bearingDeg = reading.bearingDeg,
            accuracyMeters = reading.accuracyMeters,
            timestampMs = reading.timestampMs
        )

        val currentStats = _uiState.value.stats
        var updatedStats = currentStats.copy(
            currentElevFt = pt.elevFt,
            currentSpeedMph = pt.speedMph
        )

        if (currentStats.isRecording) {
            val prevLL = demoLastLatLon
            val movedMeters = if (prevLL != null) {
                ThinPlateSpline.haversineMeters(prevLL.first, prevLL.second, pt.lat, pt.lon)
            } else 100.0
            if (movedMeters >= 4.0) {
                val prevElev = demoLastElevFt
                val drop = if (prevElev != null && prevElev > pt.elevFt && (prevElev - pt.elevFt) < 500) {
                    prevElev - pt.elevFt
                } else 0
                val addMiles = if (prevLL != null && movedMeters < 1000.0) movedMeters / 1609.344 else 0.0
                updatedStats = updatedStats.copy(
                    verticalDropFt = currentStats.verticalDropFt + drop,
                    distanceMiles = currentStats.distanceMiles + addMiles,
                    maxSpeedMph = maxOf(currentStats.maxSpeedMph, pt.speedMph)
                )
                demoTrack = (demoTrack + pt).takeLast(1500)
                demoLastElevFt = pt.elevFt
                demoLastLatLon = pt.lat to pt.lon
            }
        }

        val ds = _uiState.value.dataset
        val detection = ds?.let {
            demoAnnouncer.update(
                lat = pt.lat,
                lon = pt.lon,
                elevFt = pt.elevFt,
                speedMph = pt.speedMph,
                timestampMs = pt.timestampMs,
                lifts = it.lifts,
                trails = it.trails,
                bypassDebounce = bypassDebounce
            )
        }

        val nearest = detection?.let { det ->
            when {
                det.isOnLift && det.activeLift != null -> NearestContext(
                    label = det.activeLift.displayName,
                    isLift = true,
                    statusText = "Riding lift · ${det.activeLift.status.label}",
                    isOpen = det.activeLift.status == LiftStatus.OPEN || det.activeLift.status == LiftStatus.SCHEDULED,
                    isGroomed = false,
                    distanceMeters = det.distanceMeters
                )
                det.activeTrail != null -> {
                    val tr = det.activeTrail
                    val statusLabel = when {
                        tr.isOpen && tr.isGroomed -> "Open · Groomed ★"
                        tr.isOpen -> "Open"
                        else -> "Closed"
                    }
                    NearestContext(
                        label = tr.officialName ?: tr.displayName,
                        isLift = false,
                        statusText = "${tr.difficulty.symbol} $statusLabel",
                        isOpen = tr.isOpen,
                        isGroomed = tr.isGroomed,
                        distanceMeters = det.distanceMeters
                    )
                }
                else -> null
            }
        }

        val announcement = detection?.spokenAnnouncement
        if (announcement != null && _uiState.value.voiceAnnouncementsEnabled) {
            SkiSessionManager.speakDirect(announcement)
            showAnnouncementBanner(announcement)
        }

        _uiState.update { st ->
            val maybeFocus = if (st.followUser) {
                FocusTarget(
                    lat = pt.lat,
                    lon = pt.lon,
                    u = pt.u,
                    v = pt.v,
                    zoomOfficial = 3.2f,
                    zoomOsm = 15.8
                )
            } else st.focusTarget

            st.copy(
                currentPoint = pt,
                isOutsideActiveResort = false,
                stats = updatedStats,
                nearestContext = nearest,
                focusTarget = maybeFocus,
                visibleTracks = computeVisibleTracks(
                    activeResort = active,
                    savedDays = st.savedDays,
                    showTracks = st.showTracksOnMap,
                    hiddenKeys = st.hiddenTrackKeys,
                    isDemo = true,
                    demoPoints = demoTrack
                )
            )
        }
    }

    private fun computeVisibleTracks(
        activeResort: ResortId,
        savedDays: List<SkiDayTrack>,
        showTracks: Boolean,
        hiddenKeys: Set<String>,
        isDemo: Boolean,
        demoPoints: List<TrackPoint>
    ): List<RenderTrack> {
        if (!showTracks) return emptyList()
        val list = mutableListOf<RenderTrack>()
        val today = SkiSessionManager.todayDateIso()
        val resortDays = savedDays.filter { it.resortId == activeResort }
        // Draw older days first, today on top
        resortDays.asReversed().forEachIndexed { revIdx, day ->
            val origIdx = resortDays.size - 1 - revIdx
            if (day.key !in hiddenKeys && day.points.size >= 2) {
                list.add(
                    RenderTrack(
                        key = day.key,
                        points = day.points,
                        colorArgb = TrackPalette.colorForDay(day.dateIso, origIdx),
                        isToday = day.dateIso == today
                    )
                )
            }
        }
        if (isDemo && demoPoints.size >= 2) {
            list.add(
                RenderTrack(
                    key = "demo",
                    points = demoPoints,
                    colorArgb = TrackPalette.TODAY_GOLD,
                    isToday = true
                )
            )
        }
        return list
    }

    private fun showAnnouncementBanner(text: String) {
        bannerClearJob?.cancel()
        _uiState.update { it.copy(lastAnnouncementBanner = text) }
        bannerClearJob = viewModelScope.launch {
            delay(4500L)
            _uiState.update { it.copy(lastAnnouncementBanner = null) }
        }
    }

    private fun estimateElevationFt(lat: Double, lon: Double): Int {
        val ds = _uiState.value.dataset ?: return 8000
        var weightedElev = 0.0
        var weightSum = 0.0
        for (lodge in ds.lodges) {
            val d = ThinPlateSpline.haversineMeters(lat, lon, lodge.lat, lodge.lon).coerceAtLeast(50.0)
            val w = 1.0 / (d * d)
            weightedElev += w * lodge.elevFt
            weightSum += w
        }
        return if (weightSum > 0) (weightedElev / weightSum).toInt() else 8000
    }

    private fun computeBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(rLat2)
        val x = cos(rLat1) * sin(rLat2) - sin(rLat1) * cos(rLat2) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    override fun onCleared() {
        demoJob?.cancel()
        bannerClearJob?.cancel()
        super.onCleared()
    }
}
