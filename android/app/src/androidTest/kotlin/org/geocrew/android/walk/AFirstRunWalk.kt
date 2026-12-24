package org.geocrew.android.walk

import org.geocrew.android.R
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The first time the app opens: the permission page, then the empty home page. It has to come before every other walk,
 * as they are given the permissions for good: its name puts it first (tests run in the order of their classes' names).
 * On each emulator only the first look sees the page as it is at first; the settings show the same cards in the others.
 */
class AFirstRunWalk : Walk() {
    override val withoutPermissions get() = true

    @Test
    fun permissions() {
        assumeTrue("the permissions are given already", graph.needsPermissions(Phone.context) && !graph.hasAllFilesAccess)
        open()
        see(R.string.permissions_skip)
        shot("nothing-granted")
        Phone.grantAll()
        // As on coming back from the system's settings.
        reopen()
        see(R.string.permissions_continue)
        shot("all-granted")
        tap(R.string.permissions_continue)
        see(R.string.projects_empty_title)
        shot("home-empty")
    }
}
