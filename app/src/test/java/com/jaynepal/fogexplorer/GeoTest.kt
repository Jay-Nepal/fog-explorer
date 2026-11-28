package com.jaynepal.fogexplorer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoTest {

    @Test
    fun gridCoversSingaporeAtAbout25m() {
        assertTrue(Grid.width in 2200..2350)
        assertTrue(Grid.height in 1400..1550)
        // Marina Bay Sands is inside, Johor Bahru city centre (1.4655, 103.7578) is inside the box too,
        // but a point in the sea far east is not.
        assertTrue(Grid.cellOf(1.2834, 103.8607) >= 0)
        assertEquals(-1, Grid.cellOf(1.30, 104.30))
    }

    @Test
    fun revealRadiusTouchesAHandfulOfCells() {
        val cells = Grid.cellsWithin(1.3521, 103.8198, 30.0)
        assertTrue("got ${cells.size}", cells.size in 9..21)
        assertTrue(cells.contains(Grid.cellOf(1.3521, 103.8198)))
        // Every returned cell is within the 5x5 window around the point.
        val c = Grid.cellOf(1.3521, 103.8198)
        for (x in cells) {
            assertTrue(kotlin.math.abs(x % Grid.width - c % Grid.width) <= 2)
            assertTrue(kotlin.math.abs(x / Grid.width - c / Grid.width) <= 2)
        }
    }

    @Test
    fun distanceIsAboutRight() {
        // 0.001 degrees of latitude is about 111 m.
        val d = Grid.distanceM(1.30, 103.80, 1.301, 103.80)
        assertEquals(111.3, d, 0.5)
    }

    @Test
    fun densifyPlacesPointsEvery10m() {
        // A straight 100 m road running north.
        val lat2 = 1.30 + 100.0 / 111_320.0
        val pts = Geo.densify(doubleArrayOf(1.30, lat2), doubleArrayOf(103.80, 103.80), 10.0)
        val n = pts.size / 2
        assertEquals(11, n)
        for (i in 0 until n - 1) {
            val d = Grid.distanceM(pts[2 * i], pts[2 * i + 1], pts[2 * i + 2], pts[2 * i + 3])
            assertEquals(10.0, d, 0.05)
        }
    }

    @Test
    fun densifyCarriesSpacingAcrossBends() {
        // Two 15 m legs at a right angle: points at 0, 10, 20 (5 m after the bend), 30.
        val dLat = 15.0 / 111_320.0
        val dLon = Grid.dLon * 15.0 / Grid.CELL_M
        val pts = Geo.densify(
            doubleArrayOf(1.30, 1.30 + dLat, 1.30 + dLat),
            doubleArrayOf(103.80, 103.80, 103.80 + dLon),
            10.0
        )
        assertEquals(4, pts.size / 2)
    }

    @Test
    fun fillGapCoversCyclingSpeedGaps() {
        // Two fixes 3 s apart at 30 km/h: 25 m apart -> 3 points, the last being the fix itself.
        val lat1 = 1.30 + 25.0 / 111_320.0
        val pts = Geo.fillGap(1.30, 103.80, lat1, 103.80, 10.0, 250.0)
        assertEquals(3, pts.size / 2)
        assertEquals(lat1, pts[pts.size - 2], 1e-12)
        // Too far apart (a GPS jump or long tunnel): only the new fix.
        val far = Geo.fillGap(1.30, 103.80, 1.31, 103.80, 10.0, 250.0)
        assertEquals(1, far.size / 2)
    }

    @Test
    fun jsonStringEscapes() {
        assertEquals("\"Jalan \\\"Besar\\\"\"", Geo.jsonString("Jalan \"Besar\""))
    }
}
