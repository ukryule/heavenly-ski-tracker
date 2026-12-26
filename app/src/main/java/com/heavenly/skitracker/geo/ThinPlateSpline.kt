package com.heavenly.skitracker.geo

import kotlin.math.*

data class ControlPoint(
    val name: String,
    val lat: Double,
    val lon: Double,
    val u: Double,
    val v: Double
)

/**
 * Thin-Plate Spline (TPS) 2D non-rigid coordinate transformation mapping
 * geographic (lat, lon) <-> normalized (u, v) on the illustrated 2026-2027
 * Heavenly James Niehues trail map.
 *
 * Fits both forward (lat,lon -> u,v) and inverse (u,v -> lat,lon) splines once
 * on startup using Gaussian elimination with partial pivoting (~51 GCPs, < 1 ms).
 */
class ThinPlateSpline(private val gcps: List<ControlPoint>, regularization: Double = 2e-4) {

    private val lat0 = gcps.map { it.lat }.average()
    private val lon0 = gcps.map { it.lon }.average()
    private val cosLat0 = cos(Math.toRadians(lat0))

    private val n = gcps.size
    private val srcX = DoubleArray(n)
    private val srcY = DoubleArray(n)
    private val dstU = DoubleArray(n)
    private val dstV = DoubleArray(n)

    // Forward weights: (x, y) -> u and (x, y) -> v
    private val wU: DoubleArray
    private val wV: DoubleArray

    // Inverse weights: (u, v) -> x and (u, v) -> y
    private val invWX: DoubleArray
    private val invWY: DoubleArray

    init {
        require(n >= 4) { "ThinPlateSpline requires at least 4 control points" }
        for (i in 0 until n) {
            val g = gcps[i]
            srcX[i] = (g.lon - lon0) * cosLat0 * 111.32
            srcY[i] = (g.lat - lat0) * 111.32
            dstU[i] = g.u
            dstV[i] = g.v
        }

        val fwd = solveTps(srcX, srcY, dstU, dstV, regularization)
        wU = fwd.first
        wV = fwd.second

        // Scale UV by 10.0 to match ~10 km span conditioning of the TPS RBF kernel
        val scaledU = DoubleArray(n) { dstU[it] * 10.0 }
        val scaledV = DoubleArray(n) { dstV[it] * 10.0 }
        val inv = solveTps(scaledU, scaledV, srcX, srcY, 1e-6)
        invWX = inv.first
        invWY = inv.second
    }

    fun latLonToUv(lat: Double, lon: Double): Pair<Float, Float> {
        val x = (lon - lon0) * cosLat0 * 111.32
        val y = (lat - lat0) * 111.32
        var u = wU[n] + wU[n + 1] * x + wU[n + 2] * y
        var v = wV[n] + wV[n + 1] * x + wV[n + 2] * y
        for (i in 0 until n) {
            val r = hypot(x - srcX[i], y - srcY[i])
            val phi = rbf(r)
            u += wU[i] * phi
            v += wV[i] * phi
        }
        return u.toFloat() to v.toFloat()
    }

    fun uvToLatLon(u: Float, v: Float): Pair<Double, Double> {
        val ud = u.toDouble() * 10.0
        val vd = v.toDouble() * 10.0
        var x = invWX[n] + invWX[n + 1] * ud + invWX[n + 2] * vd
        var y = invWY[n] + invWY[n + 1] * ud + invWY[n + 2] * vd
        for (i in 0 until n) {
            val r = hypot(ud - dstU[i] * 10.0, vd - dstV[i] * 10.0)
            val phi = rbf(r)
            x += invWX[i] * phi
            y += invWY[i] * phi
        }
        val lat = lat0 + y / 111.32
        val lon = lon0 + x / (cosLat0 * 111.32)
        return lat to lon
    }

    private fun rbf(r: Double): Double = if (r > 1e-12) r * r * ln(r) else 0.0

    private fun solveTps(
        px: DoubleArray,
        py: DoubleArray,
        targetA: DoubleArray,
        targetB: DoubleArray,
        reg: Double
    ): Pair<DoubleArray, DoubleArray> {
        val dim = n + 3
        val mat = Array(dim) { DoubleArray(dim) }
        for (i in 0 until n) {
            for (j in 0 until n) {
                mat[i][j] = if (i == j) reg else rbf(hypot(px[i] - px[j], py[i] - py[j]))
            }
            mat[i][n] = 1.0
            mat[i][n + 1] = px[i]
            mat[i][n + 2] = py[i]
            mat[n][i] = 1.0
            mat[n + 1][i] = px[i]
            mat[n + 2][i] = py[i]
        }
        val rhsA = DoubleArray(dim)
        val rhsB = DoubleArray(dim)
        for (i in 0 until n) {
            rhsA[i] = targetA[i]
            rhsB[i] = targetB[i]
        }
        return solveLinearSystem(mat, rhsA, rhsB)
    }

    private fun solveLinearSystem(
        aIn: Array<DoubleArray>,
        b1In: DoubleArray,
        b2In: DoubleArray
    ): Pair<DoubleArray, DoubleArray> {
        val m = aIn.size
        val a = Array(m) { r -> aIn[r].clone() }
        val b1 = b1In.clone()
        val b2 = b2In.clone()

        for (col in 0 until m) {
            var pivot = col
            var maxAbs = abs(a[col][col])
            for (row in col + 1 until m) {
                val v = abs(a[row][col])
                if (v > maxAbs) {
                    maxAbs = v
                    pivot = row
                }
            }
            if (pivot != col) {
                val tmpRow = a[col]; a[col] = a[pivot]; a[pivot] = tmpRow
                val t1 = b1[col]; b1[col] = b1[pivot]; b1[pivot] = t1
                val t2 = b2[col]; b2[col] = b2[pivot]; b2[pivot] = t2
            }
            val diag = a[col][col]
            if (abs(diag) < 1e-14) continue
            for (row in col + 1 until m) {
                val factor = a[row][col] / diag
                if (factor == 0.0) continue
                for (c in col until m) {
                    a[row][c] -= factor * a[col][c]
                }
                b1[row] -= factor * b1[col]
                b2[row] -= factor * b2[col]
            }
        }

        val x1 = DoubleArray(m)
        val x2 = DoubleArray(m)
        for (row in m - 1 downTo 0) {
            var s1 = b1[row]
            var s2 = b2[row]
            for (c in row + 1 until m) {
                s1 -= a[row][c] * x1[c]
                s2 -= a[row][c] * x2[c]
            }
            val diag = a[row][row]
            x1[row] = if (abs(diag) > 1e-14) s1 / diag else 0.0
            x2[row] = if (abs(diag) > 1e-14) s2 / diag else 0.0
        }
        return x1 to x2
    }

    companion object {
        fun isInsideHeavenlyArea(lat: Double, lon: Double): Boolean {
            return lat in 38.88..38.99 && lon in -119.98..-119.85
        }

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
            return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
        }

        fun distanceToPolylineMeters(
            lat: Double,
            lon: Double,
            polyline: List<Pair<Double, Double>>
        ): Double {
            if (polyline.isEmpty()) return Double.MAX_VALUE
            val cosLat = cos(Math.toRadians(lat))
            val kx = 111320.0 * cosLat
            val ky = 111320.0
            var minDist = Double.MAX_VALUE
            for (i in 0 until polyline.size - 1) {
                val (aLat, aLon) = polyline[i]
                val (bLat, bLon) = polyline[i + 1]
                val ax = (aLon - lon) * kx
                val ay = (aLat - lat) * ky
                val bx = (bLon - lon) * kx
                val by = (bLat - lat) * ky
                val dx = bx - ax
                val dy = by - ay
                val len2 = dx * dx + dy * dy
                val t = if (len2 > 1e-9) (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0) else 0.0
                val px = ax + t * dx
                val py = ay + t * dy
                val d = hypot(px, py)
                if (d < minDist) minDist = d
            }
            if (polyline.size == 1) {
                minDist = haversineMeters(lat, lon, polyline[0].first, polyline[0].second)
            }
            return minDist
        }

        fun distancePointToSegment2D(
            px: Float, py: Float,
            ax: Float, ay: Float,
            bx: Float, by: Float
        ): Float {
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 1e-9f) (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f) else 0f
            return hypot(px - (ax + t * dx), py - (ay + t * dy))
        }
    }
}
