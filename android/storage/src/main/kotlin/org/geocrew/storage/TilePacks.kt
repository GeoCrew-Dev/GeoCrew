package org.geocrew.storage

import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java.io.File
import java.io.IOException
import org.geocrew.core.project.maps.GpkgTiles
import org.geocrew.core.project.maps.MbTiles
import org.geocrew.core.project.maps.PmTiles
import org.geocrew.core.project.maps.TilePack
import org.geocrew.core.project.maps.TilePack.Unusable
import org.geocrew.core.project.maps.TilePack.Wrong
import org.geocrew.core.project.maps.TileSql

/**
 * Files of tiles on the phone, opened where they are to show under a project's
 * layers (ADR 0015): never copied, never written to, and never deleted, which
 * is what Android does by itself with a database it finds damaged.
 */
object TilePacks {
    /** The files that may be packs, by their extensions. */
    val EXTENSIONS = setOf("mbtiles", "pmtiles", "gpkg")

    /** The packs in [file]: for a GeoPackage one for each of its tables of tiles, with its name; else one, with neither. An [IOException] when it is none. */
    fun tables(file: File): List<Pair<String, String>?> {
        if (!file.extension.equals("gpkg", ignoreCase = true)) return listOf(null)
        return Sql(file).use { GpkgTiles.tables(it) }.ifEmpty { throw Unusable(Wrong.NO_TILES, "${file.name} has no tiles") }
    }

    /** Opens [file], for a GeoPackage its [table] of tiles; an [IOException], [Unusable] with the reason, when it cannot be. Blocking; close it when done. */
    fun open(file: File, table: String? = null): TilePack {
        if (!file.isFile) throw IOException("${file.name} has gone")
        if (file.extension.equals("pmtiles", ignoreCase = true)) return PmTiles(file.toPath(), file.nameWithoutExtension)
        val sql = Sql(file)
        try {
            return if (table != null) GpkgTiles(sql, table) else MbTiles(sql, file.nameWithoutExtension)
        } catch (e: Throwable) {
            sql.close()
            throw e
        }
    }

    // SQLite's own errors come as an IOException, as every other thing wrong with a file does.
    private class Sql(file: File) : TileSql {
        private val db: SQLiteDatabase = guarded {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS, DatabaseErrorHandler { })
        }

        private inline fun <T> guarded(block: () -> T): T = try {
            block()
        } catch (e: SQLiteException) {
            throw Unusable(Wrong.DAMAGED, "SQLite cannot read it")
        } catch (e: IllegalStateException) {
            // Closed meanwhile, or a row too big for Android's window.
            throw IOException("it cannot be read now")
        }

        override fun rows(sql: String, vararg args: Any): List<List<Any?>> = guarded {
            // Numbers go in as numbers: Android binds every argument of a query as text, which a column of no type then never equals.
            val numbered = args.fold(sql) { s, a -> if (a is Number) s.replaceFirst("?", a.toString()) else s.replaceFirst("?", "'" + a.toString().replace("'", "''") + "'") }
            db.rawQuery(numbered, null).use { c ->
                buildList {
                    while (c.moveToNext()) add(
                        List(c.columnCount) { i ->
                            when (c.getType(i)) {
                                Cursor.FIELD_TYPE_NULL -> null
                                Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                                Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                                Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                                else -> c.getString(i)
                            }
                        },
                    )
                }
            }
        }

        override fun close() = db.close()
    }
}
