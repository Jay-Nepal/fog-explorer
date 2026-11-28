package com.jaynepal.fogexplorer

/** Small geometry helpers with no Android dependencies (so they can be unit tested). */
object Geo {

    /**
     * Places points every [stepM] metres along a line, starting at its first
     * vertex and ending at (or near) its last. Returns [lat0, lon0, lat1, lon1, ...].
     */
    fun densify(lats: DoubleArray, lons: DoubleArray, stepM: Double): DoubleArray {
        val n = minOf(lats.size, lons.size)
        if (n == 0) return DoubleArray(0)
        val out = ArrayList<Double>()
        out.add(lats[0]); out.add(lons[0])
        var since = 0.0 // metres travelled since the last emitted point
        for (i in 0 until n - 1) {
            val segment = Grid.distanceM(lats[i], lons[i], lats[i + 1], lons[i + 1])
            if (segment <= 0.0) continue
            var pos = stepM - since
            while (pos <= segment) {
                val f = pos / segment
                out.add(lats[i] + (lats[i + 1] - lats[i]) * f)
                out.add(lons[i] + (lons[i + 1] - lons[i]) * f)
                pos += stepM
            }
            since = segment - (pos - stepM)
        }
        // Close the line with its real end point unless one was just placed nearby.
        if (n > 1 && since > stepM * 0.3) {
            out.add(lats[n - 1]); out.add(lons[n - 1])
        }
        return out.toDoubleArray()
    }

    /**
     * Points every [stepM] metres from (lat0, lon0) towards (lat1, lon1), excluding the
     * start and always ending exactly at the end point. If the gap is longer than
     * [maxGapM], only the end point is returned. Result is [lat, lon, lat, lon, ...].
     */
    fun fillGap(lat0: Double, lon0: Double, lat1: Double, lon1: Double, stepM: Double, maxGapM: Double): DoubleArray {
        val d = Grid.distanceM(lat0, lon0, lat1, lon1)
        if (d <= stepM || d > maxGapM) return doubleArrayOf(lat1, lon1)
        val n = Math.ceil(d / stepM).toInt()
        val out = DoubleArray(2 * n)
        for (k in 1..n) {
            val f = k.toDouble() / n
            out[2 * (k - 1)] = lat0 + (lat1 - lat0) * f
            out[2 * (k - 1) + 1] = lon0 + (lon1 - lon0) * f
        }
        return out
    }

    /** Coordinate rounded to 6 decimals (about 10 cm) for compact GeoJSON. */
    fun fmt(v: Double): String = (Math.round(v * 1e6) / 1e6).toString()

    fun jsonString(s: String): String {
        val sb = StringBuilder(s.length + 2).append('"')
        for (ch in s) {
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch < ' ' -> sb.append(String.format("\\u%04x", ch.code))
                else -> sb.append(ch)
            }
        }
        return sb.append('"').toString()
    }
}
