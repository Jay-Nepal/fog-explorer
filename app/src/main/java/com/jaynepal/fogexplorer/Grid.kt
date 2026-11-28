package com.jaynepal.fogexplorer

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * A square grid laid over Singapore. Each cell is [CELL_M] metres on a side and
 * is identified by an Int: row * width + col. Row 0 is the northern edge, so a
 * cell's (col, row) is also its pixel position in the fog bitmap.
 */
object Grid {
    const val CELL_M = 25.0

    // Bounding box of mainland Singapore and its islands.
    const val LAT_N = 1.48
    const val LAT_S = 1.15
    const val LON_W = 103.59
    const val LON_E = 104.10

    private const val M_PER_DEG = 111_320.0
    private val cosLat = cos(Math.toRadians((LAT_N + LAT_S) / 2))

    val dLat = CELL_M / M_PER_DEG
    val dLon = CELL_M / (M_PER_DEG * cosLat)
    val width = ceil((LON_E - LON_W) / dLon).toInt()
    val height = ceil((LAT_N - LAT_S) / dLat).toInt()

    /** Exact east and south edges of the grid (a whole number of cells). */
    val lonEast get() = LON_W + width * dLon
    val latSouth get() = LAT_N - height * dLat

    fun inBounds(lat: Double, lon: Double) =
        lat < LAT_N && lat > latSouth && lon >= LON_W && lon < lonEast

    fun col(lon: Double) = floor((lon - LON_W) / dLon).toInt()
    fun row(lat: Double) = floor((LAT_N - lat) / dLat).toInt()

    /** The cell holding this point, or -1 if it is outside the grid. */
    fun cellOf(lat: Double, lon: Double): Int =
        if (inBounds(lat, lon)) row(lat) * width + col(lon) else -1

    /** Every cell that comes within [radiusM] metres of the point. */
    fun cellsWithin(lat: Double, lon: Double, radiusM: Double): IntArray {
        if (!inBounds(lat, lon)) return IntArray(0)
        val c0 = col(lon)
        val r0 = row(lat)
        // Point position in metres from the grid's north-west corner.
        val px = (lon - LON_W) / dLon * CELL_M
        val py = (LAT_N - lat) / dLat * CELL_M
        val reach = ceil(radiusM / CELL_M).toInt()
        val out = ArrayList<Int>((2 * reach + 1) * (2 * reach + 1))
        for (r in r0 - reach..r0 + reach) {
            if (r < 0 || r >= height) continue
            for (c in c0 - reach..c0 + reach) {
                if (c < 0 || c >= width) continue
                // Nearest point of this cell to the GPS point.
                val nx = px.coerceIn(c * CELL_M, (c + 1) * CELL_M)
                val ny = py.coerceIn(r * CELL_M, (r + 1) * CELL_M)
                val dx = px - nx
                val dy = py - ny
                if (dx * dx + dy * dy <= radiusM * radiusM) out.add(r * width + c)
            }
        }
        return out.toIntArray()
    }

    /** Distance in metres; flat-earth maths is accurate to centimetres at this scale. */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val x = (lon2 - lon1) * M_PER_DEG * cosLat
        val y = (lat2 - lat1) * M_PER_DEG
        return sqrt(x * x + y * y)
    }
}
