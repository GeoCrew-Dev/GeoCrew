package org.geocrew.android

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.geocrew.core.ai.QuickButton
import org.geocrew.core.ai.Trust

/** How the app is themed. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * The app's own settings, kept in its preferences. They are Compose state, so
 * the screens change as soon as a setting does.
 */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("geocrew", Context.MODE_PRIVATE)

    var themeMode by mutableStateOf(ThemeMode.entries.firstOrNull { it.name == prefs.getString(THEME, null) } ?: ThemeMode.SYSTEM)
        private set

    var dynamicColor by mutableStateOf(prefs.getBoolean(DYNAMIC, true))
        private set

    /** The user chose to keep projects in the app's own folder rather than give all-files access. */
    var ownFolderChosen by mutableStateOf(prefs.getBoolean(OWN_FOLDER, false))
        private set

    /** The permission screen has asked for location once; it does not ask again by itself. */
    var locationAsked by mutableStateOf(prefs.getBoolean(LOCATION_ASKED, false))
        private set

    /** The kind of feature the add sheet chose last: point, line or area (ADR 0017). */
    var addKind by mutableStateOf(LayerKind.entries.firstOrNull { it.name == prefs.getString(ADD_KIND, null) } ?: LayerKind.POINT)
        private set

    fun changeAddKind(kind: LayerKind) {
        addKind = kind
        prefs.edit { putString(ADD_KIND, kind.name) }
    }

    /** The permission screen has dealt with notifications: asked for them, or skipped them (the first track asks). */
    var notificationsAsked by mutableStateOf(prefs.getBoolean(NOTIFICATIONS_ASKED, false))
        private set

    /** The permission screen has dealt with background running: asked for it, or skipped it (the first track asks). */
    var batteryAsked by mutableStateOf(prefs.getBoolean(BATTERY_ASKED, false))
        private set

    /** The phone's own question about background running has come up once; no track brings it up again. */
    var batteryPrompted by mutableStateOf(prefs.getBoolean(BATTERY_PROMPTED, false))
        private set

    /** The permission screen has asked for the camera once; a photo asks again when taken. */
    var cameraAsked by mutableStateOf(prefs.getBoolean(CAMERA_ASKED, false))
        private set
    var micAsked by mutableStateOf(prefs.getBoolean(MIC_ASKED, false))
        private set

    fun setTheme(mode: ThemeMode) {
        themeMode = mode
        prefs.edit { putString(THEME, mode.name) }
    }

    /** Black on white, or white on black, with nothing see-through: for the sun on the screen, and for eyes that need it. */
    var highContrast by mutableStateOf(prefs.getBoolean(HIGH_CONTRAST, false))
        private set

    fun changeHighContrast(on: Boolean) {
        highContrast = on
        prefs.edit { putBoolean(HIGH_CONTRAST, on) }
    }

    /** Bigger buttons, farther apart, for fingers in gloves ([gloved]). */
    var gloves by mutableStateOf(prefs.getBoolean(GLOVES, false))
        private set

    fun changeGloves(on: Boolean) {
        gloves = on
        // Read again by the screen that is made anew at once.
        prefs.edit(commit = true) { putBoolean(GLOVES, on) }
    }

    fun setDynamic(on: Boolean) {
        dynamicColor = on
        prefs.edit { putBoolean(DYNAMIC, on) }
    }

    fun chooseOwnFolder() {
        ownFolderChosen = true
        prefs.edit { putBoolean(OWN_FOLDER, true) }
    }

    /** The projects are in the shared folder now (Relocation): written at once, as what they were copied from goes next. */
    fun leaveOwnFolder() {
        ownFolderChosen = false
        prefs.edit(commit = true) { putBoolean(OWN_FOLDER, false) }
    }

    /** Whether the map keeps north up: two fingers no longer turn it. */
    var rotationLocked by mutableStateOf(prefs.getBoolean(ROTATION_LOCKED, false))
        private set

    fun lockRotation(on: Boolean) {
        rotationLocked = on
        prefs.edit { putBoolean(ROTATION_LOCKED, on) }
    }

    /** Whether photos and other files go to the team on Wi-Fi only, their small pictures always (protocol v1 9.3). */
    var filesOnWifi by mutableStateOf(prefs.getBoolean(FILES_ON_WIFI, false))
        private set

    fun changeFilesOnWifi(on: Boolean) {
        filesOnWifi = on
        prefs.edit { putBoolean(FILES_ON_WIFI, on) }
    }

    /** Whether drawing snaps to the vertices and edges of features near the crosshair. */
    var snapping by mutableStateOf(prefs.getBoolean(SNAPPING, true))
        private set

    fun changeSnapping(on: Boolean) {
        snapping = on
        prefs.edit { putBoolean(SNAPPING, on) }
    }

    /** How often GNSS gives a position while a track records, in seconds (one of [TRACK_INTERVALS]); from the next start. */
    var trackInterval by mutableStateOf(prefs.getInt(TRACK_INTERVAL, DEFAULT_TRACK_INTERVAL).takeIf { it in TRACK_INTERVALS } ?: DEFAULT_TRACK_INTERVAL)
        private set

    fun changeTrackInterval(seconds: Int) {
        trackInterval = seconds
        prefs.edit { putInt(TRACK_INTERVAL, seconds) }
    }

    /** The least a track's point is from the last before it, in metres (one of [TRACK_STEPS]). */
    var trackStep by mutableStateOf(prefs.getInt(TRACK_STEP, DEFAULT_TRACK_STEP).takeIf { it in TRACK_STEPS } ?: DEFAULT_TRACK_STEP)
        private set

    fun changeTrackStep(metres: Int) {
        trackStep = metres
        prefs.edit { putInt(TRACK_STEP, metres) }
    }

    /** How near the crosshair or a tap a vertex or edge must be to be snapped to, in dp (one of [SNAP_REACHES]). */
    var snapReach by mutableStateOf(prefs.getInt(SNAP_REACH, DEFAULT_SNAP_REACH).takeIf { it in SNAP_REACHES } ?: DEFAULT_SNAP_REACH)
        private set

    fun changeSnapReach(dp: Int) {
        snapReach = dp
        prefs.edit { putInt(SNAP_REACH, dp) }
    }

    /** What the assistant may do without asking first (ADR 0011): nothing, until the user says otherwise here. */
    var trust by mutableStateOf(Trust.of(prefs.getString(TRUST, null)))
        private set

    fun changeTrust(to: Trust) {
        trust = to
        prefs.edit { putString(TRUST, to.name) }
    }

    /** What is on the map's toolbar, in order: its tools and the user's own buttons; the default until the user changes it. */
    var toolbar by mutableStateOf(BarItem.of(prefs.getString(TOOLBAR, null), QuickButton.read(prefs.getString(QUICK, null).orEmpty())))
        private set

    fun changeToolbar(items: List<BarItem>) {
        toolbar = items.distinctBy { it.id }
        prefs.edit {
            putString(TOOLBAR, BarItem.ids(toolbar))
            putString(QUICK, QuickButton.write(toolbar.mapNotNull { (it as? BarItem.Own)?.button }))
        }
    }

    /** [button] goes on the toolbar, in place of the one it was changed from, or after all the others. */
    fun putButton(button: QuickButton) {
        val i = toolbar.indexOfFirst { it is BarItem.Own && it.button.id == button.id }
        changeToolbar(if (i < 0) toolbar + BarItem.Own(button) else toolbar.toMutableList().also { it[i] = BarItem.Own(button) })
    }

    /** The most the map's tile cache may hold, in MB (MapCache). */
    var mapCacheMb by mutableStateOf(prefs.getInt(MAP_CACHE, MapCache.DEFAULT_MB))
        private set

    fun changeMapCache(mb: Int) {
        mapCacheMb = mb
        prefs.edit { putInt(MAP_CACHE, mb) }
    }

    /** How the file manager lists a folder. */
    var fileSort by mutableStateOf(FileSort.entries.firstOrNull { it.name == prefs.getString(FILE_SORT, null) } ?: FileSort.NAME)
        private set

    fun sortFilesBy(sort: FileSort) {
        fileSort = sort
        prefs.edit { putString(FILE_SORT, sort.name) }
    }

    /** CRSs picked lately (AUTH:CODE), newest first, for the CRS picker. */
    var recentCrs by mutableStateOf(prefs.getString(RECENT_CRS, null)?.split(',')?.filter { it.isNotBlank() }.orEmpty())
        private set

    /** Puts [srs] first among the recently used; definitions (WKT, PROJ strings) are not kept. */
    fun usedCrs(srs: String) {
        if (!Regex("[A-Za-z0-9_]+:[A-Za-z0-9_]+").matches(srs)) return
        recentCrs = (listOf(srs) + recentCrs.filterNot { it.equals(srs, ignoreCase = true) }).take(RECENT_CRS_KEPT)
        prefs.edit { putString(RECENT_CRS, recentCrs.joinToString(",")) }
    }

    /** The seven parameters last used for a CRS on an old datum, as they were typed: a place's are typed once, not for each layer. */
    var lastSeven: List<String>
        get() = prefs.getString(LAST_SEVEN, null)?.split(';').orEmpty()
        set(texts) = prefs.edit { putString(LAST_SEVEN, texts.joinToString(";")) }

    /** Which Tianditu map project [projectId] shows (img, vec or ter); imagery by default. */
    fun basemapKind(projectId: String): String = prefs.getString(BASEMAP_KIND + projectId, null) ?: "img"

    /** Whether the map labels each feature of a team's project [projectId] with who last edited it. */
    fun editorsShown(projectId: String): Boolean = prefs.getBoolean(EDITORS_SHOWN + projectId, false)

    /** Whether this phone shares its position with team project [projectId]'s members (protocol v1 10.3); off unless turned on. */
    fun sharingPosition(projectId: String): Boolean = prefs.getBoolean(SHARING_POSITION + projectId, false)

    fun sharePosition(projectId: String, on: Boolean) {
        prefs.edit { putBoolean(SHARING_POSITION + projectId, on) }
    }

    fun showEditors(projectId: String, on: Boolean) {
        prefs.edit { putBoolean(EDITORS_SHOWN + projectId, on) }
    }

    fun setBasemapKind(projectId: String, kind: String) {
        prefs.edit { putString(BASEMAP_KIND + projectId, kind) }
    }

    fun markLocationAsked() {
        locationAsked = true
        prefs.edit { putBoolean(LOCATION_ASKED, true) }
    }

    fun markNotificationsAsked() {
        notificationsAsked = true
        prefs.edit { putBoolean(NOTIFICATIONS_ASKED, true) }
    }

    fun markBatteryAsked() {
        batteryAsked = true
        prefs.edit { putBoolean(BATTERY_ASKED, true) }
    }

    fun markBatteryPrompted() {
        batteryPrompted = true
        prefs.edit { putBoolean(BATTERY_PROMPTED, true) }
    }

    fun markMicAsked() {
        micAsked = true
        prefs.edit { putBoolean(MIC_ASKED, true) }
    }

    fun markCameraAsked() {
        cameraAsked = true
        prefs.edit { putBoolean(CAMERA_ASKED, true) }
    }

    /**
     * The layer (by id) that points of project [projectId] go into without
     * asking, as the user chose "remember"; null to ask each time. Kept on this
     * phone only: it is the user's habit, not the project's.
     */
    fun placingLayer(projectId: String): String? = prefs.getString(PLACING_LAYER + projectId, null)

    fun setPlacingLayer(projectId: String, layerId: String?) {
        prefs.edit { if (layerId == null) remove(PLACING_LAYER + projectId) else putString(PLACING_LAYER + projectId, layerId) }
    }

    /**
     * The layers (by id) of project [projectId] that the crosshair does not
     * snap to. Kept on this phone only, as [placingLayer].
     */
    fun unsnapped(projectId: String): Set<String> = prefs.getStringSet(UNSNAPPED + projectId, null).orEmpty().toSet()

    fun setSnapsTo(projectId: String, layerId: String, on: Boolean) {
        val now = if (on) unsnapped(projectId) - layerId else unsnapped(projectId) + layerId
        prefs.edit { if (now.isEmpty()) remove(UNSNAPPED + projectId) else putStringSet(UNSNAPPED + projectId, now) }
    }

    private companion object {
        const val THEME = "theme"
        const val PLACING_LAYER = "placing_layer:"
        const val UNSNAPPED = "unsnapped_layers:"
        const val DYNAMIC = "dynamic_color"
        const val HIGH_CONTRAST = "high_contrast"
        const val GLOVES = "gloves"
        const val OWN_FOLDER = "own_folder"
        const val LOCATION_ASKED = "location_asked"
        const val CAMERA_ASKED = "camera_asked"
        const val MIC_ASKED = "mic_asked"
        const val NOTIFICATIONS_ASKED = "notifications_asked"
        const val ADD_KIND = "add_kind"
        const val BATTERY_ASKED = "battery_asked"
        const val BATTERY_PROMPTED = "battery_prompted"
        const val BASEMAP_KIND = "basemap_kind:"
        const val EDITORS_SHOWN = "editors_shown:"
        const val SHARING_POSITION = "sharing_position:"
        const val ROTATION_LOCKED = "rotation_locked"
        const val SNAPPING = "snapping"
        const val FILES_ON_WIFI = "files_on_wifi"
        const val SNAP_REACH = "snap_reach_dp"
        const val TRACK_INTERVAL = "track_interval_s"
        const val TRACK_STEP = "track_step_m"
        const val RECENT_CRS = "recent_crs"
        const val RECENT_CRS_KEPT = 8
        const val LAST_SEVEN = "last_seven"
        const val FILE_SORT = "file_sort"
        const val TOOLBAR = "toolbar"
        const val TRUST = "ai_trust"
        const val QUICK = "quick_buttons"
        const val MAP_CACHE = "map_cache_mb"
    }
}

/**
 * The app's language: the system's by default; Chinese for Chinese, English for
 * everything else. Android 13 and later can set it for the app alone.
 */
object AppLanguage {
    enum class Choice(val tag: String) { SYSTEM(""), CHINESE("zh"), ENGLISH("en") }

    val canChoose: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun current(context: Context): Choice {
        if (!canChoose) return Choice.SYSTEM
        val tag = context.getSystemService(LocaleManager::class.java).applicationLocales.get(0)?.language
        return Choice.entries.firstOrNull { it.tag.isNotEmpty() && it.tag == tag } ?: Choice.SYSTEM
    }

    /** Sets the app's language; Android then makes the screens again in it. */
    fun set(context: Context, choice: Choice) {
        if (!canChoose) return
        context.getSystemService(LocaleManager::class.java).applicationLocales =
            if (choice == Choice.SYSTEM) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(choice.tag)
    }

    /** The language the app speaks now: "zh" or "en", for names it writes into new projects. */
    fun speaking(context: Context): String =
        if (context.resources.configuration.locales[0]?.language == "zh") "zh" else "en"
}

/** The snapping distances to choose from, in dp, and the one to begin with. */
val SNAP_REACHES = listOf(8, 16, 24, 32)
const val DEFAULT_SNAP_REACH = 16

/** How often a track takes a position, in seconds, and the least step between its points, in metres: the choices and the defaults. */
val TRACK_INTERVALS = listOf(1, 2, 5, 10)
const val DEFAULT_TRACK_INTERVAL = 2
val TRACK_STEPS = listOf(2, 5, 10, 20)
const val DEFAULT_TRACK_STEP = 5
