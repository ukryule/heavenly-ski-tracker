package com.heavenly.skitracker.data

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class LiveLiftUpdate(
    val id: Int,
    val name: String,
    val status: LiftStatus,
    val waitMinutes: Int?,
    val openTime: String?,
    val closeTime: String?,
    val mountain: String
)

data class LiveTrailUpdate(
    val id: Int,
    val name: String,
    val area: String,
    val difficulty: TrailDifficulty,
    val isOpen: Boolean,
    val isGroomed: Boolean
)

data class LiveTerrainFeed(
    val timestampMs: Long?,
    val timestampLabel: String,
    val lifts: List<LiveLiftUpdate>,
    val trails: List<LiveTrailUpdate>
)

/**
 * Extracts and parses Vail Resorts' embedded `FR.TerrainStatusFeed = {...};` JSON
 * from https://www.skiheavenly.com/the-mountain/mountain-conditions/terrain-and-lift-status.aspx
 */
object TerrainStatusParser {

    private const val MARKER = "FR.TerrainStatusFeed"

    fun extractFeedJson(html: String): String? {
        var searchFrom = 0
        while (true) {
            val idx = html.indexOf(MARKER, searchFrom)
            if (idx == -1) return null
            val braceStart = html.indexOf('{', idx + MARKER.length)
            if (braceStart == -1) return null

            val candidate = extractBalancedJsonObject(html, braceStart)
            if (candidate != null && candidate.contains("\"GroomingAreas\"") && candidate.contains("\"Lifts\"")) {
                return candidate
            }
            searchFrom = idx + MARKER.length
        }
    }

    private fun extractBalancedJsonObject(text: String, startIndex: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in startIndex until text.length) {
            val ch = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return text.substring(startIndex, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    fun parseFeedJson(jsonStr: String): LiveTerrainFeed {
        val root = JSONObject(jsonStr)
        val rawDate = root.optString("Date", "")
        val (tsMs, tsLabel) = parseVailDate(rawDate)

        val lifts = mutableListOf<LiveLiftUpdate>()
        val liftsArr = root.optJSONArray("Lifts")
        if (liftsArr != null) {
            for (i in 0 until liftsArr.length()) {
                val o = liftsArr.getJSONObject(i)
                lifts.add(
                    LiveLiftUpdate(
                        id = o.optInt("Id", -1),
                        name = o.optString("Name", ""),
                        status = LiftStatus.fromCode(o.optInt("Status", 4)),
                        waitMinutes = if (o.isNull("WaitTimeInMinutes")) null else o.optInt("WaitTimeInMinutes"),
                        openTime = o.optString("OpenTime").takeIf { it.isNotBlank() && it != "null" },
                        closeTime = o.optString("CloseTime").takeIf { it.isNotBlank() && it != "null" },
                        mountain = o.optString("Mountain", "")
                    )
                )
            }
        }

        val trails = mutableListOf<LiveTrailUpdate>()
        val areasArr = root.optJSONArray("GroomingAreas")
        if (areasArr != null) {
            for (i in 0 until areasArr.length()) {
                val areaObj = areasArr.getJSONObject(i)
                val areaName = areaObj.optString("Name", "")
                val trailsArr = areaObj.optJSONArray("Trails") ?: continue
                for (j in 0 until trailsArr.length()) {
                    val t = trailsArr.getJSONObject(j)
                    trails.add(
                        LiveTrailUpdate(
                            id = t.optInt("Id", -1),
                            name = t.optString("Name", ""),
                            area = areaName,
                            difficulty = TrailDifficulty.fromCode(t.optInt("Difficulty", 2)),
                            isOpen = t.optBoolean("IsOpen", false),
                            isGroomed = !t.isNull("IsGroomed") && t.optBoolean("IsGroomed", false)
                        )
                    )
                }
            }
        }

        return LiveTerrainFeed(
            timestampMs = tsMs,
            timestampLabel = tsLabel,
            lifts = lifts,
            trails = trails
        )
    }

    fun parseVailDate(raw: String): Pair<Long?, String> {
        val msRegex = Regex("""/Date\((\d+)\)/""")
        val m = msRegex.find(raw)
        val ms = m?.groupValues?.get(1)?.toLongOrNull()
        if (ms != null) {
            val fmt = SimpleDateFormat("MMM d, h:mm a", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("America/Los_Angeles")
            return ms to "${fmt.format(Date(ms))} PT"
        }
        return null to (raw.ifBlank { "Cached snapshot" })
    }

    fun normalizeName(name: String): String {
        return name.lowercase(Locale.US)
            .replace("'", "")
            .replace("\u2019", "")
            .replace("\"", "")
            .replace("-", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
