package com.heavenly.skitracker.data

import com.heavenly.skitracker.geo.ControlPoint
import com.heavenly.skitracker.geo.ThinPlateSpline

enum class ResortId(
    val id: String,
    val displayName: String,
    val shortName: String,
    val dataAsset: String,
    val mapAsset: String,
    val statusUrl: String,
    val cacheFilename: String,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
    val centerLat: Double,
    val centerLon: Double,
    val panoramaHeadingOffsetDeg: Float
) {
    HEAVENLY(
        id = "heavenly",
        displayName = "Heavenly Mountain",
        shortName = "Heavenly",
        dataAsset = "heavenly_ski_data.json",
        mapAsset = "heavenly_official_map.jpg",
        statusUrl = "https://www.skiheavenly.com/the-mountain/mountain-conditions/terrain-and-lift-status.aspx",
        cacheFilename = "terrain_status_heavenly.json",
        minLat = 38.88,
        maxLat = 38.99,
        minLon = -119.98,
        maxLon = -119.85,
        centerLat = 38.9325,
        centerLon = -119.9105,
        panoramaHeadingOffsetDeg = 180f
    ),
    NORTHSTAR(
        id = "northstar",
        displayName = "Northstar California",
        shortName = "Northstar",
        dataAsset = "northstar_ski_data.json",
        mapAsset = "northstar_official_map.jpg",
        statusUrl = "https://www.northstarcalifornia.com/the-mountain/mountain-conditions/terrain-and-lift-status.aspx",
        cacheFilename = "terrain_status_northstar.json",
        minLat = 39.22,
        maxLat = 39.30,
        minLon = -120.18,
        maxLon = -120.08,
        centerLat = 39.2595,
        centerLon = -120.1345,
        panoramaHeadingOffsetDeg = 195f
    );

    fun contains(lat: Double, lon: Double): Boolean =
        lat in minLat..maxLat && lon in minLon..maxLon

    companion object {
        fun fromId(id: String?): ResortId = entries.find { it.id == id } ?: HEAVENLY

        /** Exact resort containing (lat, lon), or null if not physically on any supported mountain. */
        fun containing(lat: Double, lon: Double): ResortId? =
            entries.firstOrNull { it.contains(lat, lon) }

        /** Auto-detect resort when on the mountain OR approaching within 15 km (e.g. Truckee / South Lake Tahoe). */
        fun detectNearby(lat: Double, lon: Double, radiusKm: Double = 15.0): ResortId? {
            containing(lat, lon)?.let { return it }
            val nearest = entries.minByOrNull {
                ThinPlateSpline.haversineMeters(lat, lon, it.centerLat, it.centerLon)
            } ?: return null
            val distKm = ThinPlateSpline.haversineMeters(lat, lon, nearest.centerLat, nearest.centerLon) / 1000.0
            return if (distKm <= radiusKm) nearest else null
        }
    }
}

enum class LiftStatus(val code: Int, val label: String) {
    CLOSED(0, "Closed"),
    OPEN(1, "Open"),
    ON_HOLD(2, "On Hold"),
    SCHEDULED(3, "Scheduled"),
    UNKNOWN(4, "Unknown");

    companion object {
        fun fromCode(code: Int): LiftStatus = entries.find { it.code == code } ?: UNKNOWN
    }
}

enum class TrailDifficulty(val code: Int, val label: String, val symbol: String) {
    GREEN(1, "Easier", "●"),
    BLUE(2, "More Difficult", "■"),
    BLACK(3, "Most Difficult", "◆"),
    DOUBLE_BLACK(4, "Experts Only", "◆◆"),
    TERRAIN_PARK(5, "Terrain Park", "▲"),
    CANYON(7, "Extreme Canyon", "◆◆");

    companion object {
        fun fromCode(code: Int): TrailDifficulty = entries.find { it.code == code } ?: BLUE
    }
}

enum class MapMode(val label: String) {
    OFFICIAL_MAP("Official Map"),
    OSM_MAP("OSM Ski Map")
}

enum class OverlayMode(val label: String) {
    ALL_STATUS("All Status"),
    OPEN_AND_GROOMED("Open & Groomed"),
    LIFTS_ONLY("Lifts Only"),
    CLEAN_MAP("Clean Map")
}

enum class OsmTileStyle(val label: String) {
    ESRI_TOPO("Clean Topo"),
    OSM_STANDARD("OSM Map"),
    OPEN_TOPO("Contours"),
    SATELLITE("Satellite")
}

data class SkiLift(
    val id: Int,
    val officialName: String,
    val displayName: String,
    val mountain: String,
    val type: String,
    val capacity: Int?,
    val status: LiftStatus,
    val waitMinutes: Int?,
    val openTime: String? = null,
    val closeTime: String? = null,
    val coords: List<Pair<Double, Double>>,
    val uv: List<Pair<Float, Float>>,
    val centerLat: Double,
    val centerLon: Double,
    val centerU: Float,
    val centerV: Float
)

data class SkiTrail(
    val id: Int,
    val officialId: Int?,
    val officialName: String?,
    val displayName: String,
    val area: String,
    val difficulty: TrailDifficulty,
    val isOpen: Boolean,
    val isGroomed: Boolean,
    val coords: List<Pair<Double, Double>>,
    val uv: List<Pair<Float, Float>>,
    val labelLat: Double,
    val labelLon: Double,
    val labelU: Float,
    val labelV: Float
)

data class ResortLodge(
    val name: String,
    val elevFt: Int,
    val lat: Double,
    val lon: Double,
    val u: Float,
    val v: Float
)

data class DemoPoint(
    val lat: Double,
    val lon: Double,
    val elevFt: Int,
    val speedMph: Float,
    val leg: String
)

data class TrackPoint(
    val lat: Double,
    val lon: Double,
    val u: Float,
    val v: Float,
    val elevFt: Int,
    val speedMph: Float,
    val bearingDeg: Float,
    val accuracyMeters: Float,
    val timestampMs: Long
)

data class SkiDayTrack(
    val key: String,          // e.g. "2026-12-26_heavenly"
    val dateIso: String,      // "2026-12-26"
    val resortId: ResortId,
    val points: List<TrackPoint>,
    val verticalDropFt: Int,
    val distanceMiles: Double,
    val maxSpeedMph: Float
)

data class RenderTrack(
    val key: String,
    val points: List<TrackPoint>,
    val colorArgb: Long,
    val isToday: Boolean
)

data class ResortDataset(
    val resortId: ResortId,
    val mapWidth: Int,
    val mapHeight: Int,
    val gcps: List<ControlPoint>,
    val lifts: List<SkiLift>,
    val trails: List<SkiTrail>,
    val lodges: List<ResortLodge>,
    val demoRoute: List<DemoPoint>,
    val lastUpdatedLabel: String,
    val isLiveFeed: Boolean
)

sealed interface SelectedFeature {
    data class Lift(val lift: SkiLift) : SelectedFeature
    data class Trail(val trail: SkiTrail) : SelectedFeature
}

data class FocusTarget(
    val lat: Double,
    val lon: Double,
    val u: Float,
    val v: Float,
    val zoomOfficial: Float = 3.2f,
    val zoomOsm: Double = 15.8,
    val nonce: Long = System.nanoTime()
)
