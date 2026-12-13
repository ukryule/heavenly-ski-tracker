package com.heavenly.skitracker.data

import com.heavenly.skitracker.geo.ControlPoint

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

data class ResortDataset(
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
