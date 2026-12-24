package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.storage.Projects
import org.junit.Test

/** The file manager from the home page: a file's sheet, its details, renaming, deleting, a new folder, search. */
class FilesWalk : Walk() {
    @Test
    fun files() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open()
        tap(R.string.files)
        see(Projects.IMPORTS)
        shot("top")
        tap(R.string.files_sort)
        shot("sort")
        back()
        tap(Projects.IMPORTS)
        see("${sample.dem}.tif")
        shot("folder")
        val file = "${sample.points}.geojson"
        tap(R.string.files_more, beside = file)
        shot("file-menu")
        tap(R.string.files_details)
        shot("file-details")
        tap(R.string.ok)
        for ((item, name) in listOf(R.string.files_rename to "rename", R.string.delete to "delete")) {
            tap(R.string.files_more, beside = file)
            tap(item)
            shot(name)
            tap(R.string.cancel)
        }
        tap(R.string.files_new_folder)
        shot("new-folder")
        tap(R.string.cancel)
        tap(R.string.files_more, beside = file)
        tap(R.string.files_import_to_project)
        shot("which-project")
        tap(R.string.cancel)
        tap(R.string.files_search)
        type(R.string.files_search_hint, "dem")
        shot("search")
    }

    @Test
    fun joinATeam() {
        open()
        tap(R.string.team_join)
        shot("join")
        type(R.string.team_server_address, "geo.example.com")
        shot("join-typing")
        hideKeyboard()
        tap(R.string.cancel)
    }
}
