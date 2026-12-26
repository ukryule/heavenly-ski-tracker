package com.heavenly.skitracker.service

import android.content.Context
import android.content.SharedPreferences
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class LiveSessionSnapshot(
    val currentPoint: TrackPoint? = null,
    val detectedNearbyResort: ResortId? = null,
    val containingResort: ResortId? = null,
    val savedDays: List<SkiDayTrack> = emptyList(),
    val showTracksOnMap: Boolean = true,
    val hiddenTrackKeys: Set<String> = emptySet(),
    val allowDemoWhenAway: Boolean = true,
    val stats: SessionStats = SessionStats(isRecording = true),
    val nearestContext: NearestContext? = null,
    val voiceAnnouncementsEnabled: Boolean = true,
    val lastAnnouncement: Pair<String, Long>? = null
)

/**
 * Process-scoped multi-resort ski session manager driven directly by [SkiTrackingService].
 * Handles background GPS tracking, per-day/per-resort track persistence, track visibility
 * preferences, Demo-mode preference, and offline Text-to-Speech run announcements.
 */
object SkiSessionManager {

    private const val PREFS_NAME = "tahoe_ski_prefs"
    private const val KEY_SHOW_TRACKS = "show_tracks_on_map"
    private const val KEY_HIDDEN_DAYS = "hidden_track_keys"
    private const val KEY_ALLOW_DEMO = "allow_demo_when_away"
    private const val KEY_VOICE = "voice_announcements"
    private const val KEY_LAST_RESORT = "last_selected_resort"

    private const val LEGACY_TRACK_FILE = "heavenly_track_current.json"
    private const val TRACKS_DIR = "tracks"

    private val _state = MutableStateFlow(LiveSessionSnapshot())
    val state: StateFlow<LiveSessionSnapshot> = _state.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var prefs: SharedPreferences? = null
    @Volatile
    private var voiceSpeaker: VoiceSpeaker? = null

    private val datasets = mutableMapOf<ResortId, ResortDataset>()
    private val splines = mutableMapOf<ResortId, ThinPlateSpline>()
    private val dayTracksByKey = linkedMapOf<String, SkiDayTrack>()

    private val runAnnouncer = RunAnnouncerEngine()
    private var lastAnnouncerResort: ResortId? = null
    private var lastTrackElevFt: Int? = null
    private var lastTrackLatLon: Pair<Double, Double>? = null
    private var activeDayKey: String? = null
    private var pointsSinceLastSave = 0
    private var initialized = false

    @Synchronized
    fun ensureInitialized(context: Context, loadedDataset: ResortDataset? = null) {
        val ctx = context.applicationContext
        if (appContext == null) {
            appContext = ctx
            prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
        if (voiceSpeaker == null) {
            voiceSpeaker = VoiceSpeaker(ctx)
        }
        if (loadedDataset != null) {
            registerDataset(loadedDataset)
        }
        if (!initialized) {
            initialized = true
            loadPreferences()
            migrateLegacyTrackIfPresent(ctx)
            restoreAllTracksFromDisk(ctx)
        }
        // Ensure all supported resorts are loaded in background for seamless auto-detection
        val missingResorts = ResortId.entries.filter { it !in datasets }
        if (missingResorts.isNotEmpty()) {
            CoroutineScope(Dispatchers.IO).launch {
                val repo = HeavenlyRepository(ctx)
                for (r in missingResorts) {
                    runCatching {
                        val ds = repo.loadBundledDataset(r)
                        registerDataset(ds)
                    }
                }
            }
        }
    }

    @Synchronized
    fun registerDataset(ds: ResortDataset) {
        datasets[ds.resortId] = ds
        if (ds.resortId !in splines && ds.gcps.size >= 4) {
            splines[ds.resortId] = ThinPlateSpline(ds.gcps)
        }
    }

    @Synchronized
    fun getSpline(resort: ResortId): ThinPlateSpline? = splines[resort]

    fun getLastSelectedResort(): ResortId {
        return ResortId.fromId(prefs?.getString(KEY_LAST_RESORT, ResortId.HEAVENLY.id))
    }

    fun saveLastSelectedResort(resort: ResortId) {
        prefs?.edit()?.putString(KEY_LAST_RESORT, resort.id)?.apply()
    }

    fun setVoiceEnabled(enabled: Boolean, announceFeedback: Boolean = false) {
        prefs?.edit()?.putBoolean(KEY_VOICE, enabled)?.apply()
        _state.update { it.copy(voiceAnnouncementsEnabled = enabled) }
        if (enabled && announceFeedback) {
            voiceSpeaker?.speak("Run announcements on")
        }
    }

    fun setAllowDemoWhenAway(allow: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ALLOW_DEMO, allow)?.apply()
        _state.update { it.copy(allowDemoWhenAway = allow) }
    }

    fun setShowTracksOnMap(show: Boolean) {
        prefs?.edit()?.putBoolean(KEY_SHOW_TRACKS, show)?.apply()
        _state.update { it.copy(showTracksOnMap = show) }
    }

    fun setTrackDayVisible(key: String, visible: Boolean) {
        val updated = _state.value.hiddenTrackKeys.toMutableSet()
        if (visible) updated.remove(key) else updated.add(key)
        prefs?.edit()?.putStringSet(KEY_HIDDEN_DAYS, updated)?.apply()
        _state.update { it.copy(hiddenTrackKeys = updated) }
    }

    fun showAllTrackDays() {
        prefs?.edit()
            ?.putBoolean(KEY_SHOW_TRACKS, true)
            ?.putStringSet(KEY_HIDDEN_DAYS, emptySet())
            ?.apply()
        _state.update { it.copy(showTracksOnMap = true, hiddenTrackKeys = emptySet()) }
    }

    fun showOnlyTodayTracks() {
        val today = todayDateIso()
        val hidden = _state.value.savedDays
            .filter { it.dateIso != today }
            .map { it.key }
            .toSet()
        prefs?.edit()
            ?.putBoolean(KEY_SHOW_TRACKS, true)
            ?.putStringSet(KEY_HIDDEN_DAYS, hidden)
            ?.apply()
        _state.update { it.copy(showTracksOnMap = true, hiddenTrackKeys = hidden) }
    }

    @Synchronized
    fun deleteTrackDay(key: String) {
        dayTracksByKey.remove(key)
        if (activeDayKey == key) {
            lastTrackElevFt = null
            lastTrackLatLon = null
            activeDayKey = null
        }
        appContext?.let { ctx ->
            runCatching { File(File(ctx.filesDir, TRACKS_DIR), "$key.json").delete() }
        }
        val updatedHidden = _state.value.hiddenTrackKeys - key
        prefs?.edit()?.putStringSet(KEY_HIDDEN_DAYS, updatedHidden)?.apply()
        publishDayTracks(updatedHidden)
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
            activeDayKey?.let { key ->
                dayTracksByKey[key]?.let { persistDayTrackToDisk(it) }
            }
        }
    }

    @Synchronized
    fun onRealGpsReading(reading: LiveGpsReading): String {
        val containing = ResortId.containing(reading.lat, reading.lon)
        val nearby = ResortId.detectNearby(reading.lat, reading.lon)
        val targetResort = containing ?: nearby

        val spline = targetResort?.let { splines[it] }
        val (u, v) = if (containing != null && spline != null) {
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
        var updatedStats = st.stats.copy(
            currentElevFt = pt.elevFt,
            currentSpeedMph = pt.speedMph
        )

        // Record GPS track into today's per-resort day file when inside a supported resort
        if (st.stats.isRecording && containing != null) {
            val dateIso = dateIsoFromMs(pt.timestampMs)
            val key = dayKey(dateIso, containing)
            if (activeDayKey != key) {
                activeDayKey = key
                val existing = dayTracksByKey[key]
                lastTrackElevFt = existing?.points?.lastOrNull()?.elevFt
                lastTrackLatLon = existing?.points?.lastOrNull()?.let { it.lat to it.lon }
            }

            val existing = dayTracksByKey[key] ?: SkiDayTrack(
                key = key,
                dateIso = dateIso,
                resortId = containing,
                points = emptyList(),
                verticalDropFt = 0,
                distanceMiles = 0.0,
                maxSpeedMph = 0f
            )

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

                val updatedDay = existing.copy(
                    points = (existing.points + pt).takeLast(5000),
                    verticalDropFt = existing.verticalDropFt + drop,
                    distanceMiles = existing.distanceMiles + addMiles,
                    maxSpeedMph = maxOf(existing.maxSpeedMph, pt.speedMph)
                )
                dayTracksByKey[key] = updatedDay
                lastTrackElevFt = pt.elevFt
                lastTrackLatLon = pt.lat to pt.lon

                updatedStats = updatedStats.copy(
                    verticalDropFt = updatedDay.verticalDropFt,
                    distanceMiles = updatedDay.distanceMiles,
                    maxSpeedMph = updatedDay.maxSpeedMph
                )

                pointsSinceLastSave++
                if (pointsSinceLastSave >= 5) {
                    pointsSinceLastSave = 0
                    persistDayTrackToDisk(updatedDay)
                }
            } else {
                updatedStats = updatedStats.copy(
                    verticalDropFt = existing.verticalDropFt,
                    distanceMiles = existing.distanceMiles,
                    maxSpeedMph = existing.maxSpeedMph
                )
            }
        }

        // Run & lift detection + spoken run transition announcements
        if (containing != lastAnnouncerResort) {
            lastAnnouncerResort = containing
            runAnnouncer.reset()
        }
        val ds = containing?.let { datasets[it] }
        val detection = if (containing != null && ds != null) {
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

        val sortedDays = sortedDaysList()
        _state.value = st.copy(
            currentPoint = pt,
            detectedNearbyResort = nearby,
            containingResort = containing,
            savedDays = sortedDays,
            stats = updatedStats,
            nearestContext = nearest,
            lastAnnouncement = newLastAnnouncement
        )

        return if (containing == null) {
            if (nearby != null) "Near ${nearby.shortName} · GPS active"
            else "GPS active (away from Tahoe resorts)"
        } else {
            val where = nearest?.let { (if (it.isLift) "Lift: " else "Run: ") + it.label } ?: containing.shortName
            val distStr = String.format(Locale.US, "%.1f mi", updatedStats.distanceMiles)
            "$where · ${updatedStats.verticalDropFt}' vert · $distStr"
        }
    }

    fun persistTrackToDisk() {
        activeDayKey?.let { key ->
            dayTracksByKey[key]?.let { persistDayTrackToDisk(it) }
        }
    }

    private fun loadPreferences() {
        val p = prefs ?: return
        val showTracks = p.getBoolean(KEY_SHOW_TRACKS, true)
        val hidden = p.getStringSet(KEY_HIDDEN_DAYS, emptySet())?.toSet() ?: emptySet()
        val allowDemo = p.getBoolean(KEY_ALLOW_DEMO, true)
        val voice = p.getBoolean(KEY_VOICE, true)
        _state.update {
            it.copy(
                showTracksOnMap = showTracks,
                hiddenTrackKeys = hidden,
                allowDemoWhenAway = allowDemo,
                voiceAnnouncementsEnabled = voice
            )
        }
    }

    private fun migrateLegacyTrackIfPresent(ctx: Context) {
        val legacy = File(ctx.filesDir, LEGACY_TRACK_FILE)
        if (!legacy.exists()) return
        runCatching {
            val (pts, stats) = deserializeTrackJson(legacy.readText())
            if (pts.isNotEmpty()) {
                val dateIso = dateIsoFromMs(pts.first().timestampMs)
                val resort = ResortId.containing(pts.first().lat, pts.first().lon) ?: ResortId.HEAVENLY
                val key = dayKey(dateIso, resort)
                val migrated = SkiDayTrack(
                    key = key,
                    dateIso = dateIso,
                    resortId = resort,
                    points = pts,
                    verticalDropFt = stats.verticalDropFt,
                    distanceMiles = stats.distanceMiles,
                    maxSpeedMph = stats.maxSpeedMph
                )
                persistDayTrackToDisk(migrated)
            }
            legacy.delete()
        }
    }

    private fun restoreAllTracksFromDisk(ctx: Context) {
        val dir = File(ctx.filesDir, TRACKS_DIR)
        if (!dir.exists()) return
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { file ->
            runCatching {
                val day = deserializeDayTrackJson(file.readText(), file.nameWithoutExtension)
                if (day.points.isNotEmpty()) {
                    dayTracksByKey[day.key] = day
                }
            }
        }
        publishDayTracks(_state.value.hiddenTrackKeys)
    }

    private fun publishDayTracks(hiddenKeys: Set<String>) {
        val sorted = sortedDaysList()
        val today = todayDateIso()
        val todayDay = sorted.firstOrNull { it.dateIso == today }
        _state.update { st ->
            st.copy(
                savedDays = sorted,
                hiddenTrackKeys = hiddenKeys,
                stats = if (todayDay != null) {
                    st.stats.copy(
                        verticalDropFt = todayDay.verticalDropFt,
                        distanceMiles = todayDay.distanceMiles,
                        maxSpeedMph = todayDay.maxSpeedMph
                    )
                } else {
                    st.stats.copy(verticalDropFt = 0, distanceMiles = 0.0, maxSpeedMph = 0f)
                }
            )
        }
    }

    private fun sortedDaysList(): List<SkiDayTrack> =
        dayTracksByKey.values.sortedByDescending { it.dateIso + "_" + it.resortId.id }

    private fun persistDayTrackToDisk(day: SkiDayTrack) {
        val ctx = appContext ?: return
        if (day.points.isEmpty()) return
        runCatching {
            val dir = File(ctx.filesDir, TRACKS_DIR)
            dir.mkdirs()
            File(dir, "${day.key}.json").writeText(serializeDayTrackJson(day))
        }
    }

    fun dayKey(dateIso: String, resort: ResortId): String = "${dateIso}_${resort.id}"

    fun todayDateIso(): String = dateIsoFromMs(System.currentTimeMillis())

    fun dateIsoFromMs(ms: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("America/Los_Angeles")
        return fmt.format(Date(ms))
    }

    fun formatDayLabel(dateIso: String): String {
        val today = todayDateIso()
        return runCatching {
            val inFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val outFmt = SimpleDateFormat("EEE, MMM d", Locale.US)
            val d = inFmt.parse(dateIso)
            val pretty = if (d != null) outFmt.format(d) else dateIso
            if (dateIso == today) "Today · $pretty" else pretty
        }.getOrDefault(dateIso)
    }

    fun serializeDayTrackJson(day: SkiDayTrack): String {
        val root = JSONObject()
        root.put("key", day.key)
        root.put("dateIso", day.dateIso)
        root.put("resortId", day.resortId.id)
        root.put("verticalDropFt", day.verticalDropFt)
        root.put("distanceMiles", day.distanceMiles)
        root.put("maxSpeedMph", day.maxSpeedMph.toDouble())
        val arr = JSONArray()
        for (p in day.points) {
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

    fun deserializeDayTrackJson(jsonStr: String, fallbackKey: String = ""): SkiDayTrack {
        val root = JSONObject(jsonStr)
        val resortId = ResortId.fromId(root.optString("resortId", ResortId.HEAVENLY.id))
        val dateIso = root.optString("dateIso", todayDateIso())
        val key = root.optString("key").ifBlank { fallbackKey.ifBlank { dayKey(dateIso, resortId) } }
        val arr = root.optJSONArray("points")
        val pts = ArrayList<TrackPoint>(arr?.length() ?: 0)
        if (arr != null) {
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
        }
        return SkiDayTrack(
            key = key,
            dateIso = dateIso,
            resortId = resortId,
            points = pts,
            verticalDropFt = root.optInt("verticalDropFt", 0),
            distanceMiles = root.optDouble("distanceMiles", 0.0),
            maxSpeedMph = root.optDouble("maxSpeedMph", 0.0).toFloat()
        )
    }

    fun serializeTrackJson(track: List<TrackPoint>, stats: SessionStats): String {
        val day = SkiDayTrack(
            key = dayKey(todayDateIso(), ResortId.HEAVENLY),
            dateIso = todayDateIso(),
            resortId = ResortId.HEAVENLY,
            points = track,
            verticalDropFt = stats.verticalDropFt,
            distanceMiles = stats.distanceMiles,
            maxSpeedMph = stats.maxSpeedMph
        )
        return serializeDayTrackJson(day)
    }

    fun deserializeTrackJson(jsonStr: String): Pair<List<TrackPoint>, SessionStats> {
        val day = deserializeDayTrackJson(jsonStr)
        return day.points to SessionStats(
            isRecording = true,
            verticalDropFt = day.verticalDropFt,
            distanceMiles = day.distanceMiles,
            maxSpeedMph = day.maxSpeedMph
        )
    }
}
