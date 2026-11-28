package com.jaynepal.fogexplorer

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import java.io.BufferedInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream

/**
 * Loads Singapore's named streets (from OpenStreetMap, packed into the app),
 * splits them into points every [STEP_M] metres and saves them on the phone.
 */
object StreetImporter {
    const val STEP_M = 10.0

    private val ENDPOINTS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
    )

    // Named, walkable streets, roughly as CityStrides defines them: no expressways,
    // slip roads, private roads, footpaths or roads closed to pedestrians.
    private val QUERY = """
        [out:json][timeout:300];
        area["ISO3166-1"="SG"][admin_level=2]->.sg;
        way(area.sg)["highway"]["name"]
          ["highway"!~"^(motorway|motorway_link|trunk_link|construction|proposed|raceway|bus_guideway|busway|elevator|steps|platform|corridor|bridleway|footway|path|cycleway|track|via_ferrata)$"]
          ["access"!~"^(private|no)$"]
          ["foot"!~"^no$"]
          ["area"!="yes"];
        out tags geom;
    """.trimIndent()

    fun geoJsonFile(ctx: Context) = File(ctx.filesDir, "streets.geojson")

    /**
     * Street data packed into the app at build time (see .github/workflows/refresh-streets.yml).
     * The repo keeps it as sg-streets.json.gz, but Android's build tools unzip ".gz" assets
     * and drop the extension, so inside the app it is plain sg-streets.json.
     */
    private const val BUNDLED_ASSET = "sg-streets.json"

    private fun openBundled(ctx: Context): InputStream? =
        try {
            BufferedInputStream(ctx.assets.open(BUNDLED_ASSET), 64 * 1024)
        } catch (e: IOException) {
            try {
                GZIPInputStream(BufferedInputStream(ctx.assets.open("$BUNDLED_ASSET.gz"), 64 * 1024))
            } catch (e2: IOException) {
                null
            }
        }

    fun hasBundled(ctx: Context) = openBundled(ctx)?.also { it.close() } != null

    fun run(ctx: Context, db: StreetDb, progress: (String) -> Unit) {
        val bundled = openBundled(ctx)
        if (bundled != null) {
            progress("Unpacking Singapore streets…")
            bundled.use { importStream(ctx, db, it, progress) }
            return
        }

        // Fallback: ask OpenStreetMap directly (slow and sometimes refused).
        val errors = ArrayList<String>()
        for ((i, url) in ENDPOINTS.withIndex()) {
            try {
                if (i > 0) progress("That server didn't answer, trying another…")
                importFrom(ctx, db, url, progress)
                return
            } catch (e: Exception) {
                errors += "${URL(url).host}: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        throw IOException(errors.joinToString("; "))
    }

    private class CountingStream(input: InputStream) : FilterInputStream(input) {
        var bytes = 0L
        override fun read(): Int = super.read().also { if (it >= 0) bytes++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) bytes += it }
    }

    private class RawWay(val id: Long, val name: String, val highway: String, val lats: DoubleArray, val lons: DoubleArray)

    private fun importFrom(ctx: Context, streets: StreetDb, url: String, progress: (String) -> Unit) {
        progress("Asking OpenStreetMap for Singapore's streets… the server takes 2–5 minutes to prepare them")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 330_000
            setRequestProperty("User-Agent", "FogExplorer/0.1 (personal Android app)")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        try {
            conn.outputStream.use { it.write(("data=" + URLEncoder.encode(QUERY, "UTF-8")).toByteArray()) }
            if (conn.responseCode != 200) throw IOException("server answered ${conn.responseCode}")
            progress("Receiving streets…")
            importStream(ctx, streets, BufferedInputStream(conn.inputStream, 64 * 1024), progress)
        } finally {
            conn.disconnect()
        }
    }

    /** Reads Overpass-style JSON (elements with tags and geometry) and saves the streets. */
    private fun importStream(ctx: Context, streets: StreetDb, input: InputStream, progress: (String) -> Unit) {
        kotlin.run {
            val tmp = File(ctx.filesDir, "streets.geojson.tmp")
            val db = streets.writableDatabase
            val counting = CountingStream(input)
            var ways = 0
            var points = 0L

            db.beginTransaction()
            try {
                db.delete("street_point", null, null)
                db.delete("way", null, null)
                db.delete("road_cell", null, null)
                db.delete("meta", null, null)
                val insWay = db.compileStatement("INSERT OR REPLACE INTO way(id,name,highway) VALUES(?,?,?)")
                val insPt = db.compileStatement(
                    "INSERT OR REPLACE INTO street_point(way_id,seq,lat,lon,cell) VALUES(?,?,?,?,?)"
                )
                val insCell = db.compileStatement("INSERT OR IGNORE INTO road_cell(cell) VALUES(?)")

                tmp.bufferedWriter().use { w ->
                    w.write("{\"type\":\"FeatureCollection\",\"features\":[")
                    var firstFeature = true
                    JsonReader(InputStreamReader(counting, Charsets.UTF_8)).use { r ->
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "elements" -> {
                                    r.beginArray()
                                    while (r.hasNext()) {
                                        val way = readWay(r) ?: continue
                                        insWay.bindLong(1, way.id)
                                        insWay.bindString(2, way.name)
                                        insWay.bindString(3, way.highway)
                                        insWay.executeInsert()

                                        val pts = Geo.densify(way.lats, way.lons, STEP_M)
                                        for (k in 0 until pts.size / 2) {
                                            val lat = pts[2 * k]
                                            val lon = pts[2 * k + 1]
                                            val cell = Grid.cellOf(lat, lon)
                                            if (cell < 0) continue
                                            insPt.bindLong(1, way.id)
                                            insPt.bindLong(2, k.toLong())
                                            insPt.bindDouble(3, lat)
                                            insPt.bindDouble(4, lon)
                                            insPt.bindLong(5, cell.toLong())
                                            insPt.executeInsert()
                                            insCell.bindLong(1, cell.toLong())
                                            insCell.executeInsert()
                                            points++
                                        }

                                        if (!firstFeature) w.write(",")
                                        firstFeature = false
                                        w.write("{\"type\":\"Feature\",\"properties\":{\"n\":")
                                        w.write(Geo.jsonString(way.name))
                                        w.write("},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
                                        for (k in way.lats.indices) {
                                            if (k > 0) w.write(",")
                                            w.write("[" + Geo.fmt(way.lons[k]) + "," + Geo.fmt(way.lats[k]) + "]")
                                        }
                                        w.write("]}}")

                                        ways++
                                        if (ways % 500 == 0) {
                                            progress("Saving streets… ${"%,d".format(ways)} roads")
                                        }
                                    }
                                    r.endArray()
                                }
                                "remark" -> {
                                    val remark = r.nextString()
                                    if (remark.contains("error", ignoreCase = true)) throw IOException(remark)
                                }
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                    }
                    w.write("]}")
                }
                if (ways < 1000) throw IOException("only $ways streets came back, the download looks incomplete")

                db.execSQL("INSERT OR REPLACE INTO meta(k,v) VALUES('total_points', ?)", arrayOf(points.toString()))
                db.execSQL("INSERT OR REPLACE INTO meta(k,v) VALUES('ways', ?)", arrayOf(ways.toString()))
                db.execSQL(
                    "INSERT OR REPLACE INTO meta(k,v) VALUES('imported_at', ?)",
                    arrayOf(System.currentTimeMillis().toString())
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }

            val target = geoJsonFile(ctx)
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("could not save the street map")
        }
    }

    private fun readWay(r: JsonReader): RawWay? {
        var type = ""
        var id = 0L
        var name: String? = null
        var highway = ""
        val lats = ArrayList<Double>()
        val lons = ArrayList<Double>()
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "type" -> type = r.nextString()
                "id" -> id = r.nextLong()
                "tags" -> {
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "name" -> name = r.nextString()
                            "highway" -> highway = r.nextString()
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                }
                "geometry" -> {
                    r.beginArray()
                    while (r.hasNext()) {
                        if (r.peek() == JsonToken.NULL) {
                            r.nextNull()
                            continue
                        }
                        var la = Double.NaN
                        var lo = Double.NaN
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "lat" -> la = r.nextDouble()
                                "lon" -> lo = r.nextDouble()
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                        if (!la.isNaN() && !lo.isNaN()) {
                            lats.add(la)
                            lons.add(lo)
                        }
                    }
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        val n = name ?: return null
        if (type != "way" || lats.size < 2) return null
        return RawWay(id, n, highway, lats.toDoubleArray(), lons.toDoubleArray())
    }
}
