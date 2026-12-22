package org.geocrew.storage

import android.content.Context
import android.system.Os
import java.io.File
import org.geocrew.nativelib.GeoCrewNative

/**
 * Gets GeoCrew-Native ready: unpacks its data files (proj.db and GDAL's) from
 * the AAR's assets and points PROJ and GDAL at them. They are unpacked again
 * after each update of the app, and kept out of backups.
 */
object NativeData {
    private const val ASSETS = "geocrew-native"
    private var ready = false

    /** Where the data files are, once [setup] has run: proj.db is there. */
    @Volatile
    var dir: File? = null
        private set

    @Synchronized
    fun setup(context: Context) {
        if (ready) return
        val dir = File(context.noBackupFilesDir, ASSETS)
        val stamp = File(dir, ".unpacked")
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        if (!stamp.exists() || stamp.readText() != installed) {
            dir.deleteRecursively()
            dir.mkdirs()
            for (name in context.assets.list(ASSETS).orEmpty()) {
                context.assets.open("$ASSETS/$name").use { input -> File(dir, name).outputStream().use { input.copyTo(it) } }
            }
            stamp.writeText(installed) // last, so a cut-short unpacking is done again
        }
        // GDAL would index the first layer of a new GeoPackage after the commit, each row a write of its own to the disk: half
        // a minute for 5000 points, and an index with rows missing when the app is stopped in between. It reads this from here.
        Os.setenv("OGR_GPKG_ALLOW_THREADED_RTREE", "NO", true)
        // SQLite puts what a big write may have to take back in a file of its own, and before Android 13 finds no folder for it:
        // dropping a layer of more than some 64 KB failed. The cache is there on every phone.
        Os.setenv("SQLITE_TMPDIR", context.cacheDir.path, true)
        GeoCrewNative.setup(dir.path)
        this.dir = dir
        ready = true
    }
}
