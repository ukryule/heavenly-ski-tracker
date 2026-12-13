package com.heavenly.skitracker.geo

import com.heavenly.skitracker.data.SkiLift
import com.heavenly.skitracker.data.SkiTrail
import java.util.Locale

data class RunDetectionResult(
    val isOnLift: Boolean,
    val activeLift: SkiLift?,
    val activeTrail: SkiTrail?,
    val distanceMeters: Int,
    val spokenAnnouncement: String?
)

/**
 * Stateful ski-run & lift transition detector with lift suppression,
 * hysteresis/debounce at trail junctions, and per-run cooldowns.
 *
 * Pure Kotlin (no Android framework dependencies) so it is thoroughly unit-testable.
 */
class RunAnnouncerEngine(
    private val confirmFixesRequired: Int = 2,
    private val sameRunCooldownMs: Long = 45_000L
) {
    private data class ElevSample(val elevFt: Int, val lat: Double, val lon: Double, val tsMs: Long)

    private val recentSamples = ArrayDeque<ElevSample>()
    private var activeRunKey: String? = null
    private var pendingRunKey: String? = null
    private var pendingCount: Int = 0
    private var currentlyOnLift: Boolean = false
    private val lastAnnouncedAtMs = mutableMapOf<String, Long>()

    fun reset() {
        recentSamples.clear()
        activeRunKey = null
        pendingRunKey = null
        pendingCount = 0
        currentlyOnLift = false
        lastAnnouncedAtMs.clear()
    }

    fun update(
        lat: Double,
        lon: Double,
        elevFt: Int,
        speedMph: Float,
        timestampMs: Long,
        lifts: List<SkiLift>,
        trails: List<SkiTrail>,
        bypassDebounce: Boolean = false
    ): RunDetectionResult {
        // Maintain short rolling window (~5 samples) for climb / lift direction detection
        recentSamples.addLast(ElevSample(elevFt, lat, lon, timestampMs))
        while (recentSamples.size > 5) {
            recentSamples.removeFirst()
        }

        val elevDeltaFt = if (recentSamples.size >= 2) {
            elevFt - recentSamples.first().elevFt
        } else 0

        // 1. Find nearest lift & nearest trail
        var bestLift: SkiLift? = null
        var bestLiftDist = Double.MAX_VALUE
        for (lift in lifts) {
            if (lift.coords.size < 2) continue
            val d = ThinPlateSpline.distanceToPolylineMeters(lat, lon, lift.coords)
            if (d < bestLiftDist) {
                bestLiftDist = d
                bestLift = lift
            }
        }

        var bestTrail: SkiTrail? = null
        var bestTrailDist = Double.MAX_VALUE
        for (trail in trails) {
            if (trail.coords.size < 2) continue
            val d = ThinPlateSpline.distanceToPolylineMeters(lat, lon, trail.coords)
            if (d < bestTrailDist) {
                bestTrailDist = d
                bestTrail = trail
            }
        }

        // 2. Determine if skier is riding a ski lift (suppress run announcements while on lift)
        val movingUpLift = bestLift != null && isMovingAlongLiftUphill(bestLift, recentSamples)
        val climbing = elevDeltaFt >= 10
        val onLift = bestLift != null && (
            (bestLiftDist <= 42.0 && (climbing || movingUpLift)) ||
                (bestLiftDist <= 22.0 && bestLiftDist < bestTrailDist - 3.0 && speedMph <= 15f)
            )

        if (onLift) {
            if (!currentlyOnLift) {
                // Riding a lift resets active run & cooldowns so the next lap announces freshly!
                activeRunKey = null
                pendingRunKey = null
                pendingCount = 0
                lastAnnouncedAtMs.clear()
            }
            currentlyOnLift = true
            return RunDetectionResult(
                isOnLift = true,
                activeLift = bestLift,
                activeTrail = null,
                distanceMeters = bestLiftDist.toInt(),
                spokenAnnouncement = null
            )
        }

        currentlyOnLift = false

        // 3. Not on a lift: check if we are on a ski run (within 60 m)
        val trail = bestTrail
        if (trail == null || bestTrailDist > 60.0) {
            pendingRunKey = null
            pendingCount = 0
            return RunDetectionResult(
                isOnLift = false,
                activeLift = if (bestLiftDist <= 140.0) bestLift else null,
                activeTrail = if (bestTrailDist <= 140.0) trail else null,
                distanceMeters = minOf(bestLiftDist, bestTrailDist).toInt(),
                spokenAnnouncement = null
            )
        }

        val rawName = trail.officialName ?: trail.displayName
        val candidateKey = normalizeKey(rawName)

        if (candidateKey == activeRunKey) {
            pendingRunKey = null
            pendingCount = 0
            return RunDetectionResult(
                isOnLift = false,
                activeLift = null,
                activeTrail = trail,
                distanceMeters = bestTrailDist.toInt(),
                spokenAnnouncement = null
            )
        }

        // Hysteresis / debounce so momentary trail crossings don't spam announcements
        val required = if (bypassDebounce) 1 else confirmFixesRequired
        if (candidateKey == pendingRunKey) {
            pendingCount++
        } else {
            pendingRunKey = candidateKey
            pendingCount = 1
        }

        var announcement: String? = null
        if (pendingCount >= required) {
            activeRunKey = candidateKey
            pendingRunKey = null
            pendingCount = 0

            val lastTime = lastAnnouncedAtMs[candidateKey]
            val cooldownElapsed = lastTime == null || (timestampMs - lastTime) >= sameRunCooldownMs
            if (cooldownElapsed) {
                lastAnnouncedAtMs[candidateKey] = timestampMs
                announcement = buildAnnouncement(rawName, trail.isOpen, trail.isGroomed)
            }
        }

        return RunDetectionResult(
            isOnLift = false,
            activeLift = null,
            activeTrail = trail,
            distanceMeters = bestTrailDist.toInt(),
            spokenAnnouncement = announcement
        )
    }

    private fun isMovingAlongLiftUphill(lift: SkiLift, samples: ArrayDeque<ElevSample>): Boolean {
        if (samples.size < 2 || lift.coords.size < 2) return false
        val first = samples.first()
        val last = samples.last()
        val moved = ThinPlateSpline.haversineMeters(first.lat, first.lon, last.lat, last.lon)
        if (moved < 8.0) return false

        // OSM lifts are ordered bottom terminal (first) -> top terminal (last)
        val topLat = lift.coords.last().first
        val topLon = lift.coords.last().second
        val dStartToTop = ThinPlateSpline.haversineMeters(first.lat, first.lon, topLat, topLon)
        val dEndToTop = ThinPlateSpline.haversineMeters(last.lat, last.lon, topLat, topLon)
        // Moving steadily closer to the top terminal
        return (dStartToTop - dEndToTop) >= moved * 0.65
    }

    companion object {
        fun normalizeKey(name: String): String =
            name.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), " ").trim()

        fun formatSpokenRunName(rawName: String): String {
            var s = rawName.trim()
                .replace("Down Hill", "Downhill", ignoreCase = true)
                .replace("trail", "Trail")
            // Convert trailing "Upper" / "Lower" to natural spoken prefix:
            // "Mombo Lower" -> "Lower Mombo", "California Trail Upper" -> "Upper California Trail"
            val lowerSuffix = Regex("""^(.+?)\s+Lower$""", RegexOption.IGNORE_CASE).matchEntire(s)
            if (lowerSuffix != null) {
                s = "Lower ${lowerSuffix.groupValues[1]}"
            }
            val upperSuffix = Regex("""^(.+?)\s+Upper$""", RegexOption.IGNORE_CASE).matchEntire(s)
            if (upperSuffix != null) {
                s = "Upper ${upperSuffix.groupValues[1]}"
            }
            return s
        }

        fun buildAnnouncement(rawName: String, isOpen: Boolean, isGroomed: Boolean): String {
            val spoken = formatSpokenRunName(rawName)
            return when {
                !isOpen -> "Caution, entering closed run, $spoken"
                isGroomed -> "Starting $spoken, groomed"
                else -> "Starting $spoken"
            }
        }
    }
}
