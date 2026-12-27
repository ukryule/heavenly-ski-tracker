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
 * Stateful ski-run & lift transition detector with explicit lift-riding lock,
 * horizontal lift-direction tracking (immune to noisy phone GPS altitude),
 * trail-junction debounce, and per-run cooldowns.
 *
 * Pure Kotlin (no Android framework dependencies) so it is thoroughly unit-testable.
 */
class RunAnnouncerEngine(
    private val confirmFixesRequired: Int = 2,
    private val sameRunCooldownMs: Long = 45_000L
) {
    private data class MotionSample(val elevFt: Int, val lat: Double, val lon: Double, val tsMs: Long)

    private val recentSamples = ArrayDeque<MotionSample>()

    // Lift-lock state: once boarded, stays locked until arriving at the top terminal (or leaving lift line)
    private var lockedLift: SkiLift? = null
    private var reachedLockedLiftTop: Boolean = false
    private var pendingLiftId: Int? = null
    private var pendingLiftCount: Int = 0

    // Run transition state
    private var activeRunKey: String? = null
    private var pendingRunKey: String? = null
    private var pendingRunCount: Int = 0
    private val lastAnnouncedAtMs = mutableMapOf<String, Long>()

    fun reset() {
        recentSamples.clear()
        lockedLift = null
        reachedLockedLiftTop = false
        pendingLiftId = null
        pendingLiftCount = 0
        activeRunKey = null
        pendingRunKey = null
        pendingRunCount = 0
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
        recentSamples.addLast(MotionSample(elevFt, lat, lon, timestampMs))
        while (recentSamples.size > 12) {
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

        // 2. Handle active LIFT LOCK first — never trigger on runs underneath until you reach the top!
        val currentLocked = lockedLift
        if (currentLocked != null) {
            // Refresh lift object from latest list (in case status updated)
            val refreshedLift = lifts.find { it.id == currentLocked.id } ?: currentLocked
            val distToLockedLine = ThinPlateSpline.distanceToPolylineMeters(lat, lon, refreshedLift.coords)
            val topPt = refreshedLift.coords.last()
            val distToTop = ThinPlateSpline.haversineMeters(lat, lon, topPt.first, topPt.second)
            val movingUp = isMovingAlongLiftUphill(refreshedLift)
            val movingDown = isMovingAlongLiftDownhill(refreshedLift)

            if (distToTop <= 80.0) {
                reachedLockedLiftTop = true
            }

            // Unlock conditions:
            // (a) Reached top terminal and started moving off the lift (not continuing uphill on cable)
            // (b) Clearly left the lift corridor (e.g. unloaded at Gondola mid-station > 90 m away)
            // (c) Clearly skiing downhill fast (> 17 mph away from top terminal)
            val exitedAtTop = reachedLockedLiftTop && (!movingUp && (distToLockedLine > 28.0 || bestTrailDist <= 45.0))
            val leftCorridor = distToLockedLine > 90.0
            val skiingDownhillFast = movingDown && speedMph >= 17f

            if (exitedAtTop || leftCorridor || skiingDownhillFast) {
                lockedLift = null
                reachedLockedLiftTop = false
                pendingLiftId = null
                pendingLiftCount = 0
                // Fall through to run detection below!
            } else {
                // Still riding the lift — stay 100% locked and suppress ALL run triggers
                return RunDetectionResult(
                    isOnLift = true,
                    activeLift = refreshedLift,
                    activeTrail = null,
                    distanceMeters = distToLockedLine.toInt(),
                    spokenAnnouncement = null
                )
            }
        }

        // 3. Not currently locked on a lift: check if boarding & heading up a ski lift
        if (bestLift != null && bestLiftDist <= 48.0) {
            val maxLiftSpeed = if (bestLift.type in listOf("tram", "gondola")) 23f else 17f
            val topPt = bestLift.coords.last()
            val distToTop = ThinPlateSpline.haversineMeters(lat, lon, topPt.first, topPt.second)
            val movingUp = isMovingAlongLiftUphill(bestLift)
            val movingDown = isMovingAlongLiftDownhill(bestLift)
            val climbingSlowly = elevDeltaFt >= 15 && speedMph in 2f..maxLiftSpeed && !movingDown

            val looksLikeBoardingLift = !bypassDebounce &&
                distToTop > 85.0 &&
                speedMph <= maxLiftSpeed &&
                (movingUp || climbingSlowly)

            if (looksLikeBoardingLift) {
                if (pendingLiftId == bestLift.id) {
                    pendingLiftCount++
                } else {
                    pendingLiftId = bestLift.id
                    pendingLiftCount = 1
                }

                if (pendingLiftCount >= confirmFixesRequired) {
                    // LOCK onto this lift & announce once!
                    lockedLift = bestLift
                    reachedLockedLiftTop = false
                    pendingLiftId = null
                    pendingLiftCount = 0
                    // Reset run tracking so the next descent announces freshly
                    activeRunKey = null
                    pendingRunKey = null
                    pendingRunCount = 0
                    lastAnnouncedAtMs.clear()

                    return RunDetectionResult(
                        isOnLift = true,
                        activeLift = bestLift,
                        activeTrail = null,
                        distanceMeters = bestLiftDist.toInt(),
                        spokenAnnouncement = buildLiftAnnouncement(bestLift.displayName)
                    )
                }

                // While confirming lift boarding (1st fix), already suppress any trail announcement!
                return RunDetectionResult(
                    isOnLift = true,
                    activeLift = bestLift,
                    activeTrail = null,
                    distanceMeters = bestLiftDist.toInt(),
                    spokenAnnouncement = null
                )
            } else {
                pendingLiftId = null
                pendingLiftCount = 0
            }
        } else {
            pendingLiftId = null
            pendingLiftCount = 0
        }

        // 4. Skiing on a run (not on a lift)
        val trail = bestTrail
        if (trail == null || bestTrailDist > 60.0) {
            pendingRunKey = null
            pendingRunCount = 0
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
            pendingRunCount = 0
            return RunDetectionResult(
                isOnLift = false,
                activeLift = null,
                activeTrail = trail,
                distanceMeters = bestTrailDist.toInt(),
                spokenAnnouncement = null
            )
        }

        val required = if (bypassDebounce) 1 else confirmFixesRequired
        if (candidateKey == pendingRunKey) {
            pendingRunCount++
        } else {
            pendingRunKey = candidateKey
            pendingRunCount = 1
        }

        var announcement: String? = null
        if (pendingRunCount >= required) {
            activeRunKey = candidateKey
            pendingRunKey = null
            pendingRunCount = 0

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

    /**
     * Checks horizontal movement over the recent window along the lift axis toward the top terminal.
     * Uses horizontal GPS coordinates (much cleaner than noisy vertical GPS altitude).
     */
    private fun isMovingAlongLiftUphill(lift: SkiLift): Boolean {
        val (ref, cur, moved) = findDisplacedSamplePair(minMeters = 14.0) ?: return false
        val topPt = lift.coords.last()
        val dStartToTop = ThinPlateSpline.haversineMeters(ref.lat, ref.lon, topPt.first, topPt.second)
        val dEndToTop = ThinPlateSpline.haversineMeters(cur.lat, cur.lon, topPt.first, topPt.second)
        return (dStartToTop - dEndToTop) >= moved * 0.62
    }

    private fun isMovingAlongLiftDownhill(lift: SkiLift): Boolean {
        val (ref, cur, moved) = findDisplacedSamplePair(minMeters = 16.0) ?: return false
        val topPt = lift.coords.last()
        val dStartToTop = ThinPlateSpline.haversineMeters(ref.lat, ref.lon, topPt.first, topPt.second)
        val dEndToTop = ThinPlateSpline.haversineMeters(cur.lat, cur.lon, topPt.first, topPt.second)
        return (dEndToTop - dStartToTop) >= moved * 0.55
    }

    private fun findDisplacedSamplePair(minMeters: Double): Triple<MotionSample, MotionSample, Double>? {
        if (recentSamples.size < 2) return null
        val cur = recentSamples.last()
        // Walk backward to find a sample at least minMeters away (preferring a ~20–60m baseline)
        var chosen: MotionSample? = null
        var chosenDist = 0.0
        for (i in recentSamples.size - 2 downTo 0) {
            val s = recentSamples[i]
            val d = ThinPlateSpline.haversineMeters(s.lat, s.lon, cur.lat, cur.lon)
            if (d >= minMeters) {
                chosen = s
                chosenDist = d
                if (d >= 28.0) break
            }
        }
        return chosen?.let { Triple(it, cur, chosenDist) }
    }

    companion object {
        fun normalizeKey(name: String): String =
            name.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), " ").trim()

        fun formatSpokenRunName(rawName: String): String {
            var s = rawName.trim()
                .replace("Down Hill", "Downhill", ignoreCase = true)
                .replace("trail", "Trail")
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

        fun formatSpokenLiftName(rawName: String): String {
            val clean = rawName.trim()
            val lower = clean.lowercase(Locale.US)
            val hasLiftWord = listOf(
                "express", "gondola", "tram", "lift", "quad", "triple", "double", "platter", "carpet"
            ).any { lower.contains(it) }
            return if (hasLiftWord) clean else "$clean lift"
        }

        fun buildLiftAnnouncement(rawLiftName: String): String =
            "Starting ${formatSpokenLiftName(rawLiftName)}"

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
