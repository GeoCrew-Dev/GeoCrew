package org.geocrew.android.walk.pages

import android.os.Build
import org.geocrew.android.R
import org.geocrew.android.walk.Walk
import org.junit.Test

/** The settings from the home page: each of their dialogs, the permissions and About. */
class SettingsWalk : Walk() {
    @Test
    fun everySetting() {
        open()
        tap(R.string.settings)
        see(R.string.settings_theme)
        shot("top")
        if (Build.VERSION.SDK_INT >= 33) {
            tap(R.string.settings_language)
            shot("language")
            tap(R.string.cancel)
        }
        tap(R.string.settings_tianditu_key)
        shot("tianditu-key")
        type(R.string.key_hint, "not a key")
        shot("tianditu-key-wrong")
        hideKeyboard()
        tap(R.string.cancel)
        tap(R.string.map_cache_clear)
        shot("cache-clear")
        tap(R.string.cancel)
        for ((item, name) in listOf(
            R.string.settings_map_cache to "cache-size",
            R.string.settings_snap_reach to "snap-reach",
            R.string.settings_track_interval to "track-interval",
            R.string.settings_track_step to "track-step",
        )) {
            tap(item)
            shot(name)
            tap(R.string.cancel)
        }
        tap(R.string.ai_model_title)
        shot("ai-model")
        tap(R.string.cancel)
        see(R.string.about)
        shot("bottom")
        tap(R.string.settings_permissions)
        shot("permissions")
        back()
        tap(R.string.about)
        see(R.string.about_tagline)
        shot("about")
    }
}
