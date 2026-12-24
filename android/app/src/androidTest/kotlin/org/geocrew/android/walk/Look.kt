package org.geocrew.android.walk

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry

/**
 * How the phone is set for a walk. Each walk runs in the looks of the emulator it is on, so the two emulators of CI
 * share them out: Android 16 has the two in Chinese (from Android 13 on, an app can have a language of its own),
 * Android 12 the two in English, the language of the phone as it comes.
 */
enum class Look(val folder: String, val chinese: Boolean, val dark: Boolean, val landscape: Boolean, val font: Float) {
    ZH_DARK("zh-dark", chinese = true, dark = true, landscape = false, font = 1f),

    /** The largest letters Android 16 has in its settings. */
    ZH_BIG("zh-big", chinese = true, dark = false, landscape = false, font = 2f),
    EN_LIGHT("en-light", chinese = false, dark = false, landscape = false, font = 1f),
    EN_WIDE("en-wide", chinese = false, dark = false, landscape = true, font = 1f),
    ;

    companion object {
        /** The looks to walk in: this emulator's, or those named in the instrumentation argument looks (such as zh-dark,en-wide). */
        fun here(): List<Look> {
            val asked = InstrumentationRegistry.getArguments().getString("looks")?.split(',').orEmpty()
            return if (asked.isEmpty()) entries.filter { it.chinese == (Build.VERSION.SDK_INT >= 33) } else entries.filter { it.folder in asked }
        }
    }
}
