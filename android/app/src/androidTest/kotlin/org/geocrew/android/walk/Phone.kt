package org.geocrew.android.walk

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.Instrumentation
import android.app.LocaleManager
import android.app.UiAutomation
import android.content.Context
import android.graphics.Rect
import android.location.Location
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.concurrent.thread

/** The emulator a walk runs on, set and read as someone holding it would: its language, colours, letters, keyboard and position. */
object Phone {
    private val instrumentation: Instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val context: Context get() = instrumentation.targetContext
    val automation: UiAutomation get() = instrumentation.uiAutomation

    /** Walks delete every project and change the phone's settings: never on a real phone. */
    val isEmulator: Boolean get() = Build.HARDWARE in setOf("ranchu", "goldfish")

    /** Runs [command] as adb shell would (no pipes, no quotes) and gives what it printed. */
    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    /** Writes [bytes] to [path], as the shell: a folder of its own outlives the app, which is taken off after the tests. */
    fun write(path: String, bytes: ByteArray) {
        shell("mkdir -p ${path.substringBeforeLast('/')}")
        val (out, into) = automation.executeShellCommandRw("dd of=$path")
        ParcelFileDescriptor.AutoCloseOutputStream(into).use { it.write(bytes) }
        ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes() }
    }

    /** What the permission page asks for, given without it. Once given it stays: taking one back would stop the app, and the tests with it. */
    fun grantAll() {
        val name = context.packageName
        shell("appops set $name MANAGE_EXTERNAL_STORAGE allow")
        for (permission in PERMISSIONS) if (Build.VERSION.SDK_INT >= 33 || permission != NOTIFY) automation.grantRuntimePermission(name, permission)
        shell("cmd deviceidle whitelist +$name")
    }

    fun set(look: Look) {
        // The keyboard comes up as on a phone, though the emulator has the computer's.
        shell("settings put secure show_ime_with_hard_keyboard 1")
        shell("settings put system font_scale ${look.font}")
        dark(look.dark)
        turn(look.landscape)
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(if (look.chinese) "zh-CN" else "en")
        }
    }

    fun dark(on: Boolean) {
        shell("cmd uimode night ${if (on) "yes" else "no"}")
    }

    fun turn(landscape: Boolean) {
        automation.setRotation(if (landscape) UiAutomation.ROTATION_FREEZE_90 else UiAutomation.ROTATION_FREEZE_0)
    }

    // Every window on the screen, the system's too: they are given only to who asked for them.
    private fun windows(): List<AccessibilityWindowInfo> {
        val info = automation.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = info
        }
        return automation.windows.orEmpty()
    }

    /** Where the keyboard is on the screen; null while it is down. */
    fun keyboard(): Rect? {
        val window = windows().firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
        return Rect().also(window::getBoundsInScreen).takeIf { it.height() > 0 }
    }

    /** A finger on the screen at ([x], [y]), as the system passes it on: a keyboard or a dialog in the way gets it. */
    fun touch(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for ((action, at) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + 50)) {
            val event = MotionEvent.obtain(down, at, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            automation.injectInputEvent(event, true)
            event.recycle()
        }
    }

    @Volatile private var at: Pair<Double, Double>? = null

    /** The phone stands at [longitude], [latitude] from now on, as its GNSS says every half second; [leave] ends it. */
    @SuppressLint("MissingPermission")
    fun standAt(longitude: Double, latitude: Double) {
        val before = at
        at = longitude to latitude
        if (before != null) return
        shell("appops set ${context.packageName} android:mock_location allow")
        val locations = context.getSystemService(LocationManager::class.java)
        locations.addTestProvider(LocationManager.GPS_PROVIDER, ProviderProperties.Builder().setHasAltitudeSupport(true).setAccuracy(ProviderProperties.ACCURACY_FINE).build())
        locations.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
        thread(isDaemon = true) {
            while (true) {
                val (x, y) = at ?: break
                val fix = Location(LocationManager.GPS_PROVIDER).apply {
                    this.longitude = x
                    this.latitude = y
                    altitude = 812.0
                    accuracy = 4f
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                }
                runCatching { locations.setTestProviderLocation(LocationManager.GPS_PROVIDER, fix) }
                Thread.sleep(500)
            }
        }
    }

    /** The window that has the phone's attention, as the system says; not always one of the app's. */
    fun focus(): String = shell("dumpsys window displays").lineSequence().firstOrNull { "mCurrentFocus" in it }?.trim() ?: "unknown"

    /** Puts away a dialog of the system's that something is not responding or has stopped, which keeps the app from the user; whether there was one. */
    fun putDialogAway(): Boolean {
        val roots = windows().mapNotNull { it.root }
        return listOf("android:id/aerr_wait", "android:id/aerr_close").any { id ->
            roots.flatMap { it.findAccessibilityNodeInfosByViewId(id).orEmpty() }.any { it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        }
    }

    fun leave() {
        if (at == null) return
        at = null
        runCatching { context.getSystemService(LocationManager::class.java).removeTestProvider(LocationManager.GPS_PROVIDER) }
    }

    private const val NOTIFY = "android.permission.POST_NOTIFICATIONS"
    private val PERMISSIONS = listOf(
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, NOTIFY,
    )
}
