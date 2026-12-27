package com.heavenly.skitracker

import com.heavenly.skitracker.data.LiftStatus
import com.heavenly.skitracker.data.ResortId
import com.heavenly.skitracker.data.SkiDayTrack
import com.heavenly.skitracker.data.SkiLift
import com.heavenly.skitracker.data.SkiTrail
import com.heavenly.skitracker.data.TerrainStatusParser
import com.heavenly.skitracker.data.TrackPoint
import com.heavenly.skitracker.data.TrailDifficulty
import com.heavenly.skitracker.geo.ControlPoint
import com.heavenly.skitracker.geo.RunAnnouncerEngine
import com.heavenly.skitracker.geo.ThinPlateSpline
import com.heavenly.skitracker.service.SkiSessionManager
import com.heavenly.skitracker.ui.SessionStats
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.hypot

class HeavenlyCoreTest {

    @Test
    fun thinPlateSpline_matchesBundledGcpsAndRoundTrips() {
        val assetFile = File("src/main/assets/heavenly_ski_data.json")
        assertTrue("Bundled ski dataset should exist", assetFile.exists())

        val root = JSONObject(assetFile.readText())
        val gcpArr = root.getJSONArray("gcps")
        assertTrue("Expected at least 40 GCPs", gcpArr.length() >= 40)

        val gcps = (0 until gcpArr.length()).map { i ->
            val o = gcpArr.getJSONObject(i)
            ControlPoint(
                name = o.getString("name"),
                lat = o.getDouble("lat"),
                lon = o.getDouble("lon"),
                u = o.getDouble("u"),
                v = o.getDouble("v")
            )
        }

        val tps = ThinPlateSpline(gcps)
        var maxUvErr = 0.0
        var maxRoundTripMeters = 0.0
        for (g in gcps) {
            val (u, v) = tps.latLonToUv(g.lat, g.lon)
            val err = hypot(u - g.u, v - g.v)
            if (err > maxUvErr) maxUvErr = err

            val (lat2, lon2) = tps.uvToLatLon(u, v)
            val distM = ThinPlateSpline.haversineMeters(g.lat, g.lon, lat2, lon2)
            if (distM > maxRoundTripMeters) maxRoundTripMeters = distM
        }

        assertTrue("Forward TPS residual too large: $maxUvErr", maxUvErr < 0.005)
        assertTrue("Inverse TPS round-trip error too large: $maxRoundTripMeters m", maxRoundTripMeters < 25.0)
    }

    @Test
    fun terrainStatusParser_extractsAndParsesVailFeed() {
        val sampleHtml = """
            <html><head></head><body>
            <script>
            FR.TerrainStatusFeed = {"Date":"\/Date(1796871098416)\/","ResortId":7,"GroomingAreas":[
              {"Id":202,"Name":"California","Trails":[
                {"Id":2727,"Name":"Maggie's","Difficulty":1,"IsOpen":true,"IsGroomed":true},
                {"Id":2729,"Name":"World Cup","Difficulty":2,"IsOpen":false,"IsGroomed":null}
              ]}
            ],"Lifts":[
              {"Id":2771,"Name":"The Tram","Status":1,"Type":"tram","Mountain":"California","WaitTimeInMinutes":4},
              {"Id":2774,"Name":"Sky","Status":3,"Type":"quad","Mountain":"California","WaitTimeInMinutes":0},
              {"Id":2800,"Name":"Mott","Status":0,"Type":"double","Mountain":"Nevada","WaitTimeInMinutes":null}
            ]};
            FR.LiftStatusFilters = [];
            </script>
            </body></html>
        """.trimIndent()

        val extracted = TerrainStatusParser.extractFeedJson(sampleHtml)
        assertNotNull("Should extract FR.TerrainStatusFeed JSON", extracted)

        val feed = TerrainStatusParser.parseFeedJson(extracted!!)
        assertEquals(3, feed.lifts.size)
        assertEquals(2, feed.trails.size)

        val tram = feed.lifts.first { it.name == "The Tram" }
        assertEquals(LiftStatus.OPEN, tram.status)
        assertEquals(4, tram.waitMinutes)

        val sky = feed.lifts.first { it.name == "Sky" }
        assertEquals(LiftStatus.SCHEDULED, sky.status)

        val maggies = feed.trails.first { it.name == "Maggie's" }
        assertTrue(maggies.isOpen)
        assertTrue(maggies.isGroomed)

        val worldCup = feed.trails.first { it.name == "World Cup" }
        assertFalse(worldCup.isOpen)
        assertFalse(worldCup.isGroomed)
    }

    @Test
    fun resortBoundsAndPolylineDistance_workAccurately() {
        assertTrue(ThinPlateSpline.isInsideHeavenlyArea(38.9234, -119.9158))
        assertFalse(ThinPlateSpline.isInsideHeavenlyArea(37.7749, -122.4194))

        val line = listOf(38.9230 to -119.9160, 38.9180 to -119.9040)
        val distOnLine = ThinPlateSpline.distanceToPolylineMeters(38.9205, -119.9100, line)
        assertTrue("Midpoint should be ~0m from line, got $distOnLine", distOnLine < 5.0)
    }

    @Test
    fun bundledTrails_haveNoScrambledZigzags() {
        val assetFile = File("src/main/assets/heavenly_ski_data.json")
        val root = JSONObject(assetFile.readText())
        val trails = root.getJSONArray("trails")
        assertTrue(trails.length() >= 150)

        for (i in 0 until trails.length()) {
            val tr = trails.getJSONObject(i)
            val coords = tr.getJSONArray("coords")
            var sharpReversals = 0
            for (j in 1 until coords.length() - 1) {
                val p0 = coords.getJSONArray(j - 1)
                val p1 = coords.getJSONArray(j)
                val p2 = coords.getJSONArray(j + 1)
                val v1x = p1.getDouble(0) - p0.getDouble(0)
                val v1y = p1.getDouble(1) - p0.getDouble(1)
                val v2x = p2.getDouble(0) - p1.getDouble(0)
                val v2y = p2.getDouble(1) - p1.getDouble(1)
                val l1 = hypot(v1x, v1y)
                val l2 = hypot(v2x, v2y)
                if (l1 > 1e-6 && l2 > 1e-6) {
                    val cosA = (v1x * v2x + v1y * v2y) / (l1 * l2)
                    if (cosA < -0.5) sharpReversals++
                }
            }
            assertTrue(
                "Trail ${tr.getString("displayName")} has $sharpReversals sharp reversals (possible scrambled order)",
                sharpReversals <= 2
            )
        }
    }

    @Test
    fun runAnnouncer_suppressesOnLiftAndAnnouncesRunTransitions() {
        val skyLift = SkiLift(
            id = 1, officialName = "Sky", displayName = "Sky Express",
            mountain = "California", type = "quad", capacity = 4,
            status = LiftStatus.OPEN, waitMinutes = 0,
            coords = listOf(38.9235 to -119.9158, 38.9174 to -119.9024),
            uv = listOf(0.61f to 0.49f, 0.55f to 0.14f),
            centerLat = 38.920, centerLon = -119.909, centerU = 0.58f, centerV = 0.32f
        )
        val mombo = SkiTrail(
            id = 10, officialId = 100, officialName = "Mombo", displayName = "Mombo",
            area = "California", difficulty = TrailDifficulty.BLUE,
            isOpen = true, isGroomed = true,
            coords = listOf(38.9210 to -119.9210, 38.9240 to -119.9250),
            uv = listOf(0.75f to 0.42f, 0.76f to 0.50f),
            labelLat = 38.9225, labelLon = -119.9230, labelU = 0.755f, labelV = 0.46f
        )
        val momboLower = SkiTrail(
            id = 11, officialId = 101, officialName = "Mombo Lower", displayName = "Mombo Lower",
            area = "California", difficulty = TrailDifficulty.BLUE,
            isOpen = true, isGroomed = false,
            coords = listOf(38.9240 to -119.9250, 38.9265 to -119.9275),
            uv = listOf(0.76f to 0.50f, 0.77f to 0.55f),
            labelLat = 38.9252, labelLon = -119.9262, labelU = 0.765f, labelV = 0.525f
        )
        val lifts = listOf(skyLift)
        val trails = listOf(mombo, momboLower)
        val engine = RunAnnouncerEngine(confirmFixesRequired = 2, sameRunCooldownMs = 45_000L)

        // 1. Riding uphill on Sky Express directly over a crossing trail, EVEN WITH noisy GPS altitude & a mid-lift stop!
        val underLiftTrail = SkiTrail(
            id = 12, officialId = 102, officialName = "Sky Express Line", displayName = "Sky Express Line",
            area = "California", difficulty = TrailDifficulty.BLACK,
            isOpen = true, isGroomed = false,
            coords = listOf(38.9175 to -119.9026, 38.9234 to -119.9157),
            uv = listOf(0.55f to 0.14f, 0.61f to 0.49f),
            labelLat = 38.920, labelLon = -119.909, labelU = 0.58f, labelV = 0.32f
        )
        val allTrails = listOf(mombo, momboLower, underLiftTrail)

        // Start moving uphill along Sky Express from bottom -> announces "Starting Sky Express" once locked!
        val rLift0 = engine.update(38.9234, -119.9156, 8560, 9f, 1000L, lifts, allTrails)
        val rLift1 = engine.update(38.9231, -119.9149, 8590, 10f, 3000L, lifts, allTrails)
        val rLift2 = engine.update(38.9228, -119.9142, 8580, 10f, 5000L, lifts, allTrails) // noisy altitude dip!
        assertTrue(rLift2.isOnLift)
        assertEquals("Starting Sky Express", rLift2.spokenAnnouncement)

        // Mid-lift pause right over "Sky Express Line" trail -> MUST stay locked & silent (no false trail!)
        val rPause1 = engine.update(38.9228, -119.9142, 8565, 0f, 8000L, lifts, allTrails)
        val rPause2 = engine.update(38.9228, -119.9142, 8555, 0f, 11000L, lifts, allTrails)
        assertTrue(rPause1.isOnLift)
        assertTrue(rPause2.isOnLift)
        assertNull(rPause1.spokenAnnouncement)
        assertNull(rPause2.spokenAnnouncement)

        // Arrive at top of Sky Express (38.9174, -119.9024)
        val rTop = engine.update(38.9175, -119.9026, 10035, 6f, 30_000L, lifts, allTrails)
        assertTrue(rTop.isOnLift)
        assertNull(rTop.spokenAnnouncement)

        // 2. Unload & start skiing Mombo (descending) -> unlocks lift & announces on 2nd confirming fix!
        val rMombo1 = engine.update(38.9215, -119.9216, 8900, 22f, 40_000L, lifts, allTrails)
        assertFalse(rMombo1.isOnLift)
        assertNull(rMombo1.spokenAnnouncement)

        val rMombo2 = engine.update(38.9222, -119.9226, 8820, 24f, 42_000L, lifts, allTrails)
        assertEquals("Starting Mombo, groomed", rMombo2.spokenAnnouncement)

        // 3. Continuing on Mombo -> stays silent
        val rMombo3 = engine.update(38.9230, -119.9236, 8750, 24f, 44_000L, lifts, allTrails)
        assertNull(rMombo3.spokenAnnouncement)

        // 4. Transition to Mombo Lower -> announces natural "Starting Lower Mombo" on 2nd fix
        val rLow1 = engine.update(38.9250, -119.9260, 8620, 21f, 46_000L, lifts, allTrails)
        assertNull(rLow1.spokenAnnouncement)
        val rLow2 = engine.update(38.9258, -119.9268, 8540, 20f, 48_000L, lifts, allTrails)
        assertEquals("Starting Lower Mombo", rLow2.spokenAnnouncement)

        // 5. Skiing DOWNHILL directly under Sky Express -> must NOT lock onto lift, announces Sky Express Line!
        val engineDown = RunAnnouncerEngine(confirmFixesRequired = 2)
        engineDown.update(38.9185, -119.9048, 9800, 22f, 1000L, lifts, allTrails)
        val d2 = engineDown.update(38.9194, -119.9068, 9650, 24f, 3000L, lifts, allTrails)
        assertFalse("Skiing downhill under a lift must not lock as riding lift", d2.isOnLift)
        assertEquals("Starting Sky Express Line", d2.spokenAnnouncement)

        // 6. Short lift names get "lift" suffix so they don't sound identical to trails
        assertEquals("Starting Patsy's lift", RunAnnouncerEngine.buildLiftAnnouncement("Patsy's"))
        assertEquals("Starting Comstock Express", RunAnnouncerEngine.buildLiftAnnouncement("Comstock Express"))
    }

    @Test
    fun skiSessionManager_serializesAndRestoresRecordedTrack() {
        val pts = listOf(
            TrackPoint(38.9174, -119.9024, 0.547f, 0.145f, 10040, 18.5f, 220f, 5f, 1000L),
            TrackPoint(38.9220, -119.9010, 0.455f, 0.158f, 9720, 25.0f, 240f, 6f, 4000L)
        )
        val stats = SessionStats(isRecording = true, verticalDropFt = 320, distanceMiles = 0.42, maxSpeedMph = 25.0f)

        val json = SkiSessionManager.serializeTrackJson(pts, stats)
        val (restoredPts, restoredStats) = SkiSessionManager.deserializeTrackJson(json)

        assertEquals(2, restoredPts.size)
        assertEquals(38.9174, restoredPts[0].lat, 1e-6)
        assertEquals(9720, restoredPts[1].elevFt)
        assertEquals(320, restoredStats.verticalDropFt)
        assertEquals(0.42, restoredStats.distanceMiles, 1e-4)
        assertEquals(25.0f, restoredStats.maxSpeedMph, 1e-3f)
    }

    @Test
    fun northstarSplineAndTrails_areAccurateAndZigzagFree() {
        val assetFile = File("src/main/assets/northstar_ski_data.json")
        assertTrue("Bundled Northstar dataset should exist", assetFile.exists())

        val root = JSONObject(assetFile.readText())
        val gcpArr = root.getJSONArray("gcps")
        assertTrue("Expected at least 30 Northstar GCPs", gcpArr.length() >= 30)

        val gcps = (0 until gcpArr.length()).map { i ->
            val o = gcpArr.getJSONObject(i)
            ControlPoint(o.getString("name"), o.getDouble("lat"), o.getDouble("lon"), o.getDouble("u"), o.getDouble("v"))
        }
        val tps = ThinPlateSpline(gcps)
        for (g in gcps) {
            val (u, v) = tps.latLonToUv(g.lat, g.lon)
            assertTrue("Northstar TPS error too high on ${g.name}", hypot(u - g.u, v - g.v) < 0.005)
            val (lat2, lon2) = tps.uvToLatLon(u, v)
            assertTrue(
                "Northstar inverse TPS error too high on ${g.name}",
                ThinPlateSpline.haversineMeters(g.lat, g.lon, lat2, lon2) < 25.0
            )
        }

        val trails = root.getJSONArray("trails")
        assertTrue(trails.length() >= 120)
        for (i in 0 until trails.length()) {
            val tr = trails.getJSONObject(i)
            val coords = tr.getJSONArray("coords")
            var sharpReversals = 0
            for (j in 1 until coords.length() - 1) {
                val p0 = coords.getJSONArray(j - 1)
                val p1 = coords.getJSONArray(j)
                val p2 = coords.getJSONArray(j + 1)
                val v1x = p1.getDouble(0) - p0.getDouble(0)
                val v1y = p1.getDouble(1) - p0.getDouble(1)
                val v2x = p2.getDouble(0) - p1.getDouble(0)
                val v2y = p2.getDouble(1) - p1.getDouble(1)
                val l1 = hypot(v1x, v1y)
                val l2 = hypot(v2x, v2y)
                if (l1 > 1e-6 && l2 > 1e-6 && (v1x * v2x + v1y * v2y) / (l1 * l2) < -0.5) {
                    sharpReversals++
                }
            }
            assertTrue("Northstar trail ${tr.getString("displayName")} zigzagged", sharpReversals <= 2)
        }
    }

    @Test
    fun resortDetectionAndPerDayTracks_workForHeavenlyAndNorthstar() {
        assertEquals(ResortId.HEAVENLY, ResortId.containing(38.9234, -119.9158))
        assertEquals(ResortId.NORTHSTAR, ResortId.containing(39.2543, -120.1393))
        assertNull(ResortId.containing(37.7749, -122.4194))

        // Approaching Truckee (~8 km from Northstar) auto-detects Northstar
        assertEquals(ResortId.NORTHSTAR, ResortId.detectNearby(39.3279, -120.1833))
        // San Francisco does not trigger auto-detect
        assertNull(ResortId.detectNearby(37.7749, -122.4194))

        val day = SkiDayTrack(
            key = "2026-12-26_northstar",
            dateIso = "2026-12-26",
            resortId = ResortId.NORTHSTAR,
            points = listOf(TrackPoint(39.2414, -120.1396, 0.526f, 0.080f, 8610, 22f, 320f, 5f, 5000L)),
            verticalDropFt = 1750,
            distanceMiles = 2.4,
            maxSpeedMph = 31.2f
        )
        val restored = SkiSessionManager.deserializeDayTrackJson(SkiSessionManager.serializeDayTrackJson(day))
        assertEquals(ResortId.NORTHSTAR, restored.resortId)
        assertEquals("2026-12-26", restored.dateIso)
        assertEquals(1750, restored.verticalDropFt)
        assertEquals(1, restored.points.size)
    }
}
