package com.jaynepal.fogexplorer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Your own history: GPS points, cleared fog cells and walked street points.
 * Small, and included in Android's automatic backup.
 */
class ExploreDb(ctx: Context) : SQLiteOpenHelper(ctx, "explore.db", null, 1) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE track_point(id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, " +
                "lat REAL NOT NULL, lon REAL NOT NULL, acc REAL)"
        )
        db.execSQL("CREATE TABLE explored_cell(cell INTEGER PRIMARY KEY, t INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE visited_point(way_id INTEGER NOT NULL, seq INTEGER NOT NULL, " +
                "lat REAL NOT NULL, lon REAL NOT NULL, t INTEGER NOT NULL, " +
                "PRIMARY KEY(way_id, seq)) WITHOUT ROWID"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
}

/**
 * Singapore's streets from OpenStreetMap, split into points every 10 m.
 * Large but re-downloadable, so it is left out of backups.
 */
class StreetDb(ctx: Context) : SQLiteOpenHelper(ctx, "streets.db", null, 1) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE way(id INTEGER PRIMARY KEY, name TEXT NOT NULL, highway TEXT)")
        db.execSQL("CREATE INDEX way_name ON way(name)")
        db.execSQL(
            "CREATE TABLE street_point(way_id INTEGER NOT NULL, seq INTEGER NOT NULL, " +
                "lat REAL NOT NULL, lon REAL NOT NULL, cell INTEGER NOT NULL, " +
                "PRIMARY KEY(way_id, seq)) WITHOUT ROWID"
        )
        db.execSQL("CREATE INDEX street_point_cell ON street_point(cell)")
        db.execSQL("CREATE TABLE road_cell(cell INTEGER PRIMARY KEY)")
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun meta(key: String): String? =
        readableDatabase.rawQuery("SELECT v FROM meta WHERE k=?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
}
