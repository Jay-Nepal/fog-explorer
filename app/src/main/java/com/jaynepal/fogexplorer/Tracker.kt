package com.jaynepal.fogexplorer

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.BitSet

/**
 * The app's brain, shared by the tracking service and the map screen (same process).
 * Every accepted GPS fix clears fog cells and marks nearby street points as walked.
 */
object Tracker {
    const val REVEAL_M = 30.0 // fog cleared within this distance of you
    const val MATCH_M = 20.0 // a street point counts as walked within this distance
    private const val MAX_ACCURACY_M = 30f
    private const val MAX_SPEED_MS = 50.0 // faster than this is a GPS jump, not you
    private const val FILL_STEP_M = 10.0 // spacing of in-between points when fixes are far apart
    private const val MAX_GAP_M = 250.0 // don't draw straight lines across longer gaps
    private const val MAX_GAP_S = 60.0 // ...or across gaps longer than a minute

    data class Stats(
        val streetsReady: Boolean = false,
        val pointsTotal: Long = 0,
        val pointsVisited: Long = 0,
        val roadCells: Int = 0,
        val roadCellsExplored: Int = 0,
        val cellsExplored: Int = 0,
    )

    data class Fix(val lat: Double, val lon: Double, val accuracy: Float, val counted: Boolean)

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val stats = MutableStateFlow(Stats())
    val fix = MutableStateFlow<Fix?>(null)
    val tracking = MutableStateFlow(false)
    val gpsOff = MutableStateFlow(false)
    val importing = MutableStateFlow(false)
    val importStatus = MutableStateFlow<String?>(null)
    val streetsVersion = MutableStateFlow(0)
    val visitedVersion = MutableStateFlow(0)
    val newCells = MutableSharedFlow<IntArray>(extraBufferCapacity = 512)

    private lateinit var app: Context
    private lateinit var explore: ExploreDb
    private lateinit var streets: StreetDb
    private var initialized = false

    private val explored = BitSet()
    private val road = BitSet()
    private var roadExplored = 0
    private var visitedCount = 0L
    private var pointsTotal = 0L

    private var lastLat = Double.NaN
    private var lastLon = Double.NaN
    private var lastT = 0L
    private var insVisited: SQLiteStatement? = null

    @Synchronized
    fun init(ctx: Context) {
        if (initialized) return
        app = ctx.applicationContext
        explore = ExploreDb(app)
        streets = StreetDb(app)
        explore.readableDatabase.rawQuery("SELECT cell FROM explored_cell", null).use { c ->
            while (c.moveToNext()) {
                val cell = c.getInt(0)
                if (cell >= 0) explored.set(cell)
            }
        }
        loadStreets()
        initialized = true
    }

    private fun loadStreets() {
        road.clear()
        streets.readableDatabase.rawQuery("SELECT cell FROM road_cell", null).use { c ->
            while (c.moveToNext()) road.set(c.getInt(0))
        }
        pointsTotal = streets.meta("total_points")?.toLongOrNull() ?: 0L
        visitedCount = DatabaseUtils.queryNumEntries(explore.readableDatabase, "visited_point")
        val both = explored.clone() as BitSet
        both.and(road)
        roadExplored = both.cardinality()
        publishStats()
    }

    private fun publishStats() {
        stats.value = Stats(
            streetsReady = pointsTotal > 0,
            pointsTotal = pointsTotal,
            pointsVisited = visitedCount,
            roadCells = road.cardinality(),
            roadCellsExplored = roadExplored,
            cellsExplored = explored.cardinality(),
        )
    }

    @Synchronized
    fun exploredSnapshot(): IntArray {
        val out = IntArray(explored.cardinality())
        var i = 0
        var bit = explored.nextSetBit(0)
        while (bit >= 0) {
            out[i++] = bit
            bit = explored.nextSetBit(bit + 1)
        }
        return out
    }

    @Synchronized
    fun startSession() {
        lastLat = Double.NaN
        lastLon = Double.NaN
        lastT = 0L
    }

    /** Called by the location service for every GPS fix. */
    @Synchronized
    fun onFix(lat: Double, lon: Double, accuracy: Float, time: Long) {
        val usable = accuracy <= MAX_ACCURACY_M && Grid.inBounds(lat, lon)
        fix.value = Fix(lat, lon, accuracy, usable)
        if (!usable) return

        // Positions to credit for this fix: the fix itself, plus the straight line
        // back to the previous fix when they're far apart (cycling, or a short
        // GPS dropout under a bridge), so the fog and streets have no gaps.
        var path = doubleArrayOf(lat, lon)
        if (!lastLat.isNaN()) {
            val d = Grid.distanceM(lastLat, lastLon, lat, lon)
            val dt = maxOf(1L, time - lastT) / 1000.0
            if (d / dt > MAX_SPEED_MS) return
            if (d < 3.0) return // standing still: nothing new to record
            if (dt <= MAX_GAP_S) path = Geo.fillGap(lastLat, lastLon, lat, lon, FILL_STEP_M, MAX_GAP_M)
        }
        lastLat = lat
        lastLon = lon
        lastT = time

        val db = explore.writableDatabase
        val fresh = ArrayList<Int>()
        var walked = 0
        db.beginTransaction()
        try {
            db.execSQL("INSERT INTO track_point(t,lat,lon,acc) VALUES(?,?,?,?)", arrayOf<Any>(time, lat, lon, accuracy))
            for (k in 0 until path.size / 2) {
                val pLat = path[2 * k]
                val pLon = path[2 * k + 1]
                for (cell in Grid.cellsWithin(pLat, pLon, REVEAL_M)) {
                    if (explored.get(cell)) continue
                    explored.set(cell)
                    if (road.get(cell)) roadExplored++
                    fresh.add(cell)
                    db.execSQL("INSERT OR IGNORE INTO explored_cell(cell,t) VALUES(?,?)", arrayOf<Any>(cell, time))
                }
                if (pointsTotal > 0) walked += matchStreets(pLat, pLon, time, db)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        if (fresh.isNotEmpty()) newCells.tryEmit(fresh.toIntArray())
        if (walked > 0) visitedVersion.value++
        if (fresh.isNotEmpty() || walked > 0) publishStats()
    }

    /** Marks street points within [MATCH_M] of the fix as walked. Returns how many were new. */
    private fun matchStreets(lat: Double, lon: Double, time: Long, db: SQLiteDatabase): Int {
        val cells = Grid.cellsWithin(lat, lon, MATCH_M)
        if (cells.isEmpty()) return 0
        val ins = insVisited ?: db.compileStatement(
            "INSERT OR IGNORE INTO visited_point(way_id,seq,lat,lon,t) VALUES(?,?,?,?,?)"
        ).also { insVisited = it }
        var added = 0
        streets.readableDatabase.rawQuery(
            "SELECT way_id, seq, lat, lon FROM street_point WHERE cell IN (${cells.joinToString(",")})",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val pLat = c.getDouble(2)
                val pLon = c.getDouble(3)
                if (Grid.distanceM(lat, lon, pLat, pLon) > MATCH_M) continue
                ins.clearBindings()
                ins.bindLong(1, c.getLong(0))
                ins.bindLong(2, c.getLong(1))
                ins.bindDouble(3, pLat)
                ins.bindDouble(4, pLon)
                ins.bindLong(5, time)
                if (ins.executeUpdateDelete() > 0) added++
            }
        }
        visitedCount += added
        return added
    }

    /** Downloads the streets, then credits any walking you did before the download. */
    fun startImport() {
        if (importing.value) return
        importing.value = true
        importStatus.value = "Loading Singapore streets…"
        scope.launch(Dispatchers.IO) {
            try {
                StreetImporter.run(app, streets) { importStatus.value = it }
                importStatus.value = "Matching your earlier walks to streets…"
                rematchAll()
                importStatus.value = null
                streetsVersion.value++
                visitedVersion.value++
            } catch (e: Exception) {
                importStatus.value = "Couldn't load streets (${e.message ?: e.javaClass.simpleName}). Tap Load to try again."
            } finally {
                importing.value = false
            }
        }
    }

    @Synchronized
    private fun rematchAll() {
        loadStreets()
        val db = explore.writableDatabase
        val cursor = db.rawQuery("SELECT lat, lon, t FROM track_point ORDER BY id", null)
        db.beginTransaction()
        try {
            var pLat = Double.NaN
            var pLon = Double.NaN
            var pT = 0L
            cursor.use { c ->
                while (c.moveToNext()) {
                    val lat = c.getDouble(0)
                    val lon = c.getDouble(1)
                    val t = c.getLong(2)
                    val path = if (!pLat.isNaN() && (t - pT) / 1000.0 <= MAX_GAP_S)
                        Geo.fillGap(pLat, pLon, lat, lon, FILL_STEP_M, MAX_GAP_M)
                    else doubleArrayOf(lat, lon)
                    for (k in 0 until path.size / 2) matchStreets(path[2 * k], path[2 * k + 1], t, db)
                    pLat = lat; pLon = lon; pT = t
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        publishStats()
    }

    /** Walked and total street points for every road with this name. */
    fun streetProgress(name: String): Pair<Long, Long> {
        val ids = ArrayList<Long>()
        streets.readableDatabase.rawQuery("SELECT id FROM way WHERE name=?", arrayOf(name)).use { c ->
            while (c.moveToNext()) ids.add(c.getLong(0))
        }
        if (ids.isEmpty()) return 0L to 0L
        val list = ids.joinToString(",")
        val total = DatabaseUtils.longForQuery(
            streets.readableDatabase, "SELECT COUNT(*) FROM street_point WHERE way_id IN ($list)", null
        )
        val walked = DatabaseUtils.longForQuery(
            explore.readableDatabase, "SELECT COUNT(*) FROM visited_point WHERE way_id IN ($list)", null
        )
        return walked to total
    }

    /** Walked stretches of street as GeoJSON lines, for the green map layer. */
    fun visitedGeoJson(): String {
        val sb = StringBuilder(4096).append("{\"type\":\"FeatureCollection\",\"features\":[")
        var firstFeature = true
        val run = StringBuilder()
        var runLen = 0
        var curWay = Long.MIN_VALUE
        var lastSeq = Long.MIN_VALUE

        fun flush() {
            if (runLen >= 2) {
                if (!firstFeature) sb.append(',')
                firstFeature = false
                sb.append("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
                    .append(run).append("]}}")
            }
            run.setLength(0)
            runLen = 0
        }

        explore.readableDatabase.rawQuery(
            "SELECT way_id, seq, lat, lon FROM visited_point ORDER BY way_id, seq", null
        ).use { c ->
            while (c.moveToNext()) {
                val way = c.getLong(0)
                val seq = c.getLong(1)
                if (way != curWay || seq != lastSeq + 1) flush()
                curWay = way
                lastSeq = seq
                if (runLen > 0) run.append(',')
                run.append('[').append(Geo.fmt(c.getDouble(3))).append(',').append(Geo.fmt(c.getDouble(2))).append(']')
                runLen++
            }
        }
        flush()
        return sb.append("]}").toString()
    }
}
