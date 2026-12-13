package com.heavenly.skitracker.service

import android.content.Context
import com.heavenly.skitracker.data.*
import com.heavenly.skitracker.geo.RunAnnouncerEngine
import com.heavenly.skitracker.geo.ThinPlateSpline
import com.heavenly.skitracker.ui.NearestContext
import com.heavenly.skitracker.ui.SessionStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class LiveSessionSnapshot(
    val currentPoint: TrackPoint? = null,
    val isRealLocationAtHeavenly: Boolean = false,
    val isOutsideResort: Boolean = false,
    val recordedTrack: List<TrackPoint> = emptyList(),
    val stats: SessionStats = SessionStats(isRecording = true),
    val nearestContext: NearestContext? = null,
    val voiceAnnouncementsEnabled: Boolean = true,
    val lastAnnouncement: Pair<String, Long>? = null
)

/**
 * Process-scoped ski tracking session manager owned by the app process and driven
 * directly by [SkiTrackingService]. Because GPS ingestion, track recording, disk
 * persistence, and TextToSpeech run announcements all happen here rather than only
 * inside the Activity ViewModel, tracking + recording + voice alerts keep running
 * reliably in the background with the screen locked in your ski jacket.
 */
object SkiSessionManager {

    private const val TRACK_FILE_NAME = "heavenly_track_current.json"

    private val _state = MutableStateFlow(LiveSessionSnapshot())
    val state: StateFlow<LiveSessionSnapshot> = _state.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var dataset: ResortDataset? = null
    @Volatile
    private var tps: ThinPlateSpline? = null
    @Volatile
    private var voiceSpeaker: VoiceSpeaker? = null

    private val runAnnouncer = RunAnnouncerEngine()
    private var lastTrackElevFt: Int? = null
    private var lastTrackLatLon: Pair<Double, Double>? = null
    private var pointsSinceLastSave = 0
    private var initializedFromDisk = false

    @Synchronized
    fun ensureInitialized(context: Context, loadedDataset: ResortDataset? = null) {
        val ctx = context.applicationContext
        if (appContext == null) {
            appContext = ctx
        }
        if (voiceSpeaker == null) {
            voiceSpeaker = VoiceSpeaker(ctx)
        }
        if (loadedDataset != null) {
            dataset = loadedDataset
            if (tps == null && loadedDataset.gcps.size >= 4) {
                tps = ThinPlateSpline(loadedDataset.gcps)
            }
        }
        if (!initializedFromDisk) {
            initializedFromDisk = true
            restoreTrackFromDisk(ctx)
        }
        // If started directly by the Foreground Service after process restart, load bundled trails/GCPs in background
        if (dataset == null) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching {
                    val repo = HeavenlyRepository(ctx)
                    val bundled = repo.loadBundledDataset()
                    updateDataset(bundled)
                }
            }
        }
    }

    fun updateDataset(updated: ResortDataset) {
        dataset = updated
        if (tps == null && updated.gcps.size >= 4) {
            tps = ThinPlateSpline(updated.gcps)
        }
    }

    fun getSpline(): ThinPlateSpline? = tps

    fun setVoiceEnabled(enabled: Boolean, announceFeedback: Boolean = false) {
        _state.update { it.copy(voiceAnnouncementsEnabled = enabled) }
        if (enabled && announceFeedback) {
            voiceSpeaker?.speak("Run announcements on")
        }
    }

    fun speakDirect(text: String) {
        if (_state.value.voiceAnnouncementsEnabled) {
            voiceSpeaker?.speak(text)
        }
    }

    fun setRecording(recording: Boolean) {
        _state.update { st ->
            st.copy(stats = st.stats.copy(isRecording = recording))
        }
        if (recording) {
            val cur = _state.value.currentPoint
            lastTrackElevFt = cur?.elevFt
            lastTrackLatLon = cur?.let { it.lat to it.lon }
        } else {
            persistTrackToDisk()
        }
    }

    fun clearRecordedTrack() {
        lastTrackElevFt = null
        lastTrackLatLon = null
        pointsSinceLastSave = 0
        _state.update { st ->
            st.copy(
                recordedTrack = emptyList(),
                stats = SessionStats(
                    isRecording = st.stats.isRecording,
                    currentElevFt = st.stats.currentElevFt,
                    currentSpeedMph = st.stats.currentSpeedMph
                )
            )
        }
        appContext?.let { ctx ->
            runCatching { File(ctx.filesDir, TRACK_FILE_NAME).delete() }
        }
    }

    /**
     * Called directly from [SkiTrackingService] on every real GPS fix (foreground OR background).
     * Returns a concise status string for updating the foreground service notification.
     */
    @Synchronized
    fun onRealGpsReading(reading: LiveGpsReading): String {
        val inside = ThinPlateSpline.isInsideHeavenlyArea(reading.lat, reading.lon)
        val spline = tps
        val (u, v) = if (inside && spline != null) {
            spline.latLonToUv(reading.lat, reading.lon)
        } else {
            0.5f to 0.5f
        }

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

        val st = _state.value
        var newTrack = st.recordedTrack
        var updatedStats = st.stats.copy(
            currentElevFt = pt.elevFt,
            currentSpeedMph = pt.speedMph
        )

        // Record GPS track whenever recording is active (auto-enabled by default!)
        if (st.stats.isRecording && inside) {
            val prevLL = lastTrackLatLon
            val movedMeters = if (prevLL != null) {
                ThinPlateSpline.haversineMeters(prevLL.first, prevLL.second, pt.lat, pt.lon)
            } else 100.0

            if (movedMeters >= 4.0) {
                val prevElev = lastTrackElevFt
                val drop = if (prevElev != null && prevElev > pt.elevFt && (prevElev - pt.elevFt) < 500) {
                    prevElev - pt.elevFt
                } else 0
                val addMiles = if (prevLL != null && movedMeters < 1000.0) movedMeters / 1609.344 else 0.0
                updatedStats = updatedStats.copy(
                    verticalDropFt = st.stats.verticalDropFt + drop,
                    distanceMiles = st.stats.distanceMiles + addMiles,
                    maxSpeedMph = maxOf(st.stats.maxSpeedMph, pt.speedMph)
                )
                newTrack = (newTrack + pt).takeLast(5000)
                lastTrackElevFt = pt.elevFt
                lastTrackLatLon = pt.lat to pt.lon

                pointsSinceLastSave++
                if (pointsSinceLastSave >= 5) {
                    pointsSinceLastSave = 0
                    persistTrackToDisk(newTrack, updatedStats)
                }
            }
        }

        val ds = dataset
        val detection = if (inside && ds != null) {
            runAnnouncer.update(
                lat = pt.lat,
                lon = pt.lon,
                elevFt = pt.elevFt,
                speedMph = pt.speedMph,
                timestampMs = pt.timestampMs,
                lifts = ds.lifts,
                trails = ds.trails,
                bypassDebounce = false
            )
        } else null

        val nearest = detection?.let { det ->
            when {
                det.isOnLift && det.activeLift != null -> {
                    val lift = det.activeLift
                    NearestContext(
                        label = lift.displayName,
                        isLift = true,
                        statusText = "Riding lift · " + lift.status.label +
                            (lift.waitMinutes?.takeIf { it > 0 }?.let { " · ${it}m wait" } ?: ""),
                        isOpen = lift.status == LiftStatus.OPEN || lift.status == LiftStatus.SCHEDULED,
                        isGroomed = false,
                        distanceMeters = det.distanceMeters
                    )
                }
                det.activeTrail != null -> {
                    val trail = det.activeTrail
                    val statusLabel = when {
                        trail.isOpen && trail.isGroomed -> "Open · Groomed ★"
                        trail.isOpen -> "Open"
                        else -> "Closed"
                    }
                    NearestContext(
                        label = trail.officialName ?: trail.displayName,
                        isLift = false,
                        statusText = "${trail.difficulty.symbol} $statusLabel",
                        isOpen = trail.isOpen,
                        isGroomed = trail.isGroomed,
                        distanceMeters = det.distanceMeters
                    )
                }
                det.activeLift != null -> {
                    val lift = det.activeLift
                    NearestContext(
                        label = lift.displayName,
                        isLift = true,
                        statusText = lift.status.label,
                        isOpen = lift.status == LiftStatus.OPEN || lift.status == LiftStatus.SCHEDULED,
                        isGroomed = false,
                        distanceMeters = det.distanceMeters
                    )
                }
                else -> null
            }
        }

        val announcement = detection?.spokenAnnouncement
        var newLastAnnouncement = st.lastAnnouncement
        if (announcement != null && st.voiceAnnouncementsEnabled) {
            voiceSpeaker?.speak(announcement)
            newLastAnnouncement = announcement to System.currentTimeMillis()
        }

        _state.value = st.copy(
            currentPoint = pt,
            isRealLocationAtHeavenly = inside,
            isOutsideResort = !inside,
            recordedTrack = newTrack,
            stats = updatedStats,
            nearestContext = nearest,
            lastAnnouncement = newLastAnnouncement
        )

        return if (!inside) {
            "GPS active (outside Heavenly)"
        } else {
            val where = nearest?.let { (if (it.isLift) "Lift: " else "Run: ") + it.label } ?: "On Heavenly"
            val distStr = String.format(Locale.US, "%.1f mi", updatedStats.distanceMiles)
            "$where · ${updatedStats.verticalDropFt}' vert · $distStr"
        }
    }

    fun serializeTrackJson(track: List<TrackPoint>, stats: SessionStats): String {
        val root = JSONObject()
        root.put("verticalDropFt", stats.verticalDropFt)
        root.put("distanceMiles", stats.distanceMiles)
        root.put("maxSpeedMph", stats.maxSpeedMph.toDouble())
        val arr = JSONArray()
        for (p in track) {
            val o = JSONArray()
            o.put(p.lat)
            o.put(p.lon)
            o.put(p.u.toDouble())
            o.put(p.v.toDouble())
            o.put(p.elevFt)
            o.put(p.speedMph.toDouble())
            o.put(p.bearingDeg.toDouble())
            o.put(p.accuracyMeters.toDouble())
            o.put(p.timestampMs)
            arr.put(o)
        }
        root.put("points", arr)
        return root.toString()
    }

    fun deserializeTrackJson(jsonStr: String): Pair<List<TrackPoint>, SessionStats> {
        val root = JSONObject(jsonStr)
        val stats = SessionStats(
            isRecording = true,
            verticalDropFt = root.optInt("verticalDropFt", 0),
            distanceMiles = root.optDouble("distanceMiles", 0.0),
            maxSpeedMph = root.optDouble("maxSpeedMph", 0.0).toFloat()
        )
        val arr = root.optJSONArray("points") ?: return emptyList<TrackPoint>() to stats
        val pts = ArrayList<TrackPoint>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONArray(i)
            pts.add(
                TrackPoint(
                    lat = o.getDouble(0),
                    lon = o.getDouble(1),
                    u = o.getDouble(2).toFloat(),
                    v = o.getDouble(3).toFloat(),
                    elevFt = o.getInt(4),
                    speedMph = o.getDouble(5).toFloat(),
                    bearingDeg = o.getDouble(6).toFloat(),
                    accuracyMeters = o.getDouble(7).toFloat(),
                    timestampMs = o.getLong(8)
                )
            )
        }
        return pts to stats
    }

    fun persistTrackToDisk(
        track: List<TrackPoint> = _state.value.recordedTrack,
        stats: SessionStats = _state.value.stats
    ) {
        val ctx = appContext ?: return
        if (track.isEmpty()) return
        runCatching {
            val json = serializeTrackJson(track, stats)
            File(ctx.filesDir, TRACK_FILE_NAME).writeText(json)
        }
    }

    private fun restoreTrackFromDisk(ctx: Context) {
        val file = File(ctx.filesDir, TRACK_FILE_NAME)
        if (!file.exists()) return
        runCatching {
            val (pts, stats) = deserializeTrackJson(file.readText())
            if (pts.isNotEmpty()) {
                val last = pts.last()
                lastTrackElevFt = last.elevFt
                lastTrackLatLon = last.lat to last.lon
                _state.update { st ->
                    st.copy(
                        recordedTrack = pts,
                        stats = stats.copy(
                            isRecording = st.stats.isRecording,
                            currentElevFt = last.elevFt
                        )
                    )
                }
            }
        }
    }
}
