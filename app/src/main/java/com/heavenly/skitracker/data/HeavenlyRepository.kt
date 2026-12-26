package com.heavenly.skitracker.data

import android.content.Context
import com.heavenly.skitracker.geo.ControlPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class HeavenlyRepository(private val context: Context) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun loadBundledDataset(resort: ResortId = ResortId.HEAVENLY): ResortDataset =
        withContext(Dispatchers.IO) {
            val raw = context.assets.open(resort.dataAsset).bufferedReader().use { it.readText() }
            val root = JSONObject(raw)

            val gcps = mutableListOf<ControlPoint>()
            val gcpArr = root.getJSONArray("gcps")
            for (i in 0 until gcpArr.length()) {
                val g = gcpArr.getJSONObject(i)
                gcps.add(
                    ControlPoint(
                        name = g.getString("name"),
                        lat = g.getDouble("lat"),
                        lon = g.getDouble("lon"),
                        u = g.getDouble("u"),
                        v = g.getDouble("v")
                    )
                )
            }

            val lifts = mutableListOf<SkiLift>()
            val liftsArr = root.getJSONArray("lifts")
            for (i in 0 until liftsArr.length()) {
                val o = liftsArr.getJSONObject(i)
                lifts.add(
                    SkiLift(
                        id = o.getInt("id"),
                        officialName = o.getString("officialName"),
                        displayName = o.getString("displayName"),
                        mountain = o.optString("mountain", ""),
                        type = o.optString("type", ""),
                        capacity = if (o.isNull("capacity")) null else o.optInt("capacity"),
                        status = LiftStatus.fromCode(o.optInt("defaultStatus", 0)),
                        waitMinutes = if (o.isNull("defaultWaitMinutes")) null else o.optInt("defaultWaitMinutes"),
                        coords = parseLatLonArray(o.getJSONArray("coords")),
                        uv = parseUvArray(o.getJSONArray("uv")),
                        centerLat = o.getDouble("centerLat"),
                        centerLon = o.getDouble("centerLon"),
                        centerU = o.getDouble("centerU").toFloat(),
                        centerV = o.getDouble("centerV").toFloat()
                    )
                )
            }

            val trails = mutableListOf<SkiTrail>()
            val trailsArr = root.getJSONArray("trails")
            for (i in 0 until trailsArr.length()) {
                val o = trailsArr.getJSONObject(i)
                trails.add(
                    SkiTrail(
                        id = o.getInt("id"),
                        officialId = if (o.isNull("officialId")) null else o.optInt("officialId"),
                        officialName = if (o.isNull("officialName")) null else o.optString("officialName"),
                        displayName = o.getString("displayName"),
                        area = o.optString("area", ""),
                        difficulty = TrailDifficulty.fromCode(o.optInt("difficulty", 2)),
                        isOpen = o.optBoolean("defaultOpen", false),
                        isGroomed = o.optBoolean("defaultGroomed", false),
                        coords = parseLatLonArray(o.getJSONArray("coords")),
                        uv = parseUvArray(o.getJSONArray("uv")),
                        labelLat = o.getDouble("labelLat"),
                        labelLon = o.getDouble("labelLon"),
                        labelU = o.getDouble("labelU").toFloat(),
                        labelV = o.getDouble("labelV").toFloat()
                    )
                )
            }

            val lodges = mutableListOf<ResortLodge>()
            val lodgesArr = root.getJSONArray("lodges")
            for (i in 0 until lodgesArr.length()) {
                val o = lodgesArr.getJSONObject(i)
                lodges.add(
                    ResortLodge(
                        name = o.getString("name"),
                        elevFt = o.getInt("elevFt"),
                        lat = o.getDouble("lat"),
                        lon = o.getDouble("lon"),
                        u = o.getDouble("u").toFloat(),
                        v = o.getDouble("v").toFloat()
                    )
                )
            }

            val demoRoute = mutableListOf<DemoPoint>()
            val demoArr = root.getJSONArray("demoRoute")
            for (i in 0 until demoArr.length()) {
                val o = demoArr.getJSONObject(i)
                demoRoute.add(
                    DemoPoint(
                        lat = o.getDouble("lat"),
                        lon = o.getDouble("lon"),
                        elevFt = o.getInt("elevFt"),
                        speedMph = o.getDouble("speedMph").toFloat(),
                        leg = o.getString("leg")
                    )
                )
            }

            val (_, defaultLabel) = TerrainStatusParser.parseVailDate(root.optString("defaultFeedDate", ""))
            var dataset = ResortDataset(
                resortId = resort,
                mapWidth = root.getInt("officialMapWidth"),
                mapHeight = root.getInt("officialMapHeight"),
                gcps = gcps,
                lifts = lifts,
                trails = trails,
                lodges = lodges,
                demoRoute = demoRoute,
                lastUpdatedLabel = "Bundled · $defaultLabel",
                isLiveFeed = false
            )

            // Apply disk-cached live feed for this resort if available
            val cacheFile = File(context.filesDir, resort.cacheFilename)
            if (cacheFile.exists()) {
                runCatching {
                    val cachedFeed = TerrainStatusParser.parseFeedJson(cacheFile.readText())
                    dataset = applyFeed(dataset, cachedFeed, isLive = false, prefix = "Cached · ")
                }
            }
            dataset
        }

    suspend fun fetchLiveStatus(current: ResortDataset): Result<ResortDataset> = withContext(Dispatchers.IO) {
        runCatching {
            val resort = current.resortId
            val req = Request.Builder()
                .url(resort.statusUrl)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
                .header("Accept", "text/html,application/xhtml+xml")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("HTTP ${resp.code} from ${resort.shortName}")
                }
                val html = resp.body?.string() ?: error("Empty response from ${resort.shortName}")
                val feedJson = TerrainStatusParser.extractFeedJson(html)
                    ?: error("Could not find FR.TerrainStatusFeed on status page")

                runCatching {
                    File(context.filesDir, resort.cacheFilename).writeText(feedJson)
                }

                val feed = TerrainStatusParser.parseFeedJson(feedJson)
                applyFeed(current, feed, isLive = true, prefix = "Live · ")
            }
        }
    }

    fun applyFeed(
        dataset: ResortDataset,
        feed: LiveTerrainFeed,
        isLive: Boolean,
        prefix: String
    ): ResortDataset {
        val liftById = feed.lifts.associateBy { it.id }
        val liftByName = feed.lifts.associateBy { TerrainStatusParser.normalizeName(it.name) }

        val trailById = feed.trails.associateBy { it.id }
        val trailByName = feed.trails.associateBy { TerrainStatusParser.normalizeName(it.name) }

        val updatedLifts = dataset.lifts.map { lift ->
            val u = liftById[lift.id] ?: liftByName[TerrainStatusParser.normalizeName(lift.officialName)]
            if (u != null) {
                lift.copy(
                    status = u.status,
                    waitMinutes = u.waitMinutes,
                    openTime = u.openTime,
                    closeTime = u.closeTime
                )
            } else lift
        }

        val updatedTrails = dataset.trails.map { trail ->
            val u = trail.officialId?.let { trailById[it] }
                ?: trail.officialName?.let { trailByName[TerrainStatusParser.normalizeName(it)] }
                ?: trailByName[TerrainStatusParser.normalizeName(trail.displayName)]
            if (u != null) {
                trail.copy(
                    isOpen = u.isOpen,
                    isGroomed = u.isGroomed,
                    difficulty = u.difficulty
                )
            } else trail
        }

        return dataset.copy(
            lifts = updatedLifts,
            trails = updatedTrails,
            lastUpdatedLabel = "$prefix${feed.timestampLabel}",
            isLiveFeed = isLive
        )
    }

    private fun parseLatLonArray(arr: org.json.JSONArray): List<Pair<Double, Double>> {
        val list = ArrayList<Pair<Double, Double>>(arr.length())
        for (i in 0 until arr.length()) {
            val p = arr.getJSONArray(i)
            list.add(p.getDouble(0) to p.getDouble(1))
        }
        return list
    }

    private fun parseUvArray(arr: org.json.JSONArray): List<Pair<Float, Float>> {
        val list = ArrayList<Pair<Float, Float>>(arr.length())
        for (i in 0 until arr.length()) {
            val p = arr.getJSONArray(i)
            list.add(p.getDouble(0).toFloat() to p.getDouble(1).toFloat())
        }
        return list
    }
}
