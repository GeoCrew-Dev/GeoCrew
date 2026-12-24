package org.geocrew.android.walk.ai

import java.io.File
import org.geocrew.android.R
import org.geocrew.android.walk.Walk
import org.geocrew.core.files.FileActions
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.sample.SampleData
import org.junit.Test

/** The first time: from the empty home page to the sample project, some of the list done, and the sample deleted again. */
class FirstStepsWalk : Walk() {
    @Test
    fun sampleFromStartToEnd() {
        val data = SampleData(look.chinese)
        open()
        see(R.string.first_try)
        shot("home")
        tap(R.string.first_try)
        see(R.string.first_title, seconds = 60)
        shot("list")
        back()
        gone(R.string.first_title)
        shot("map")
        tap(R.string.map_place)
        shot("which-layer")
        tap(data.outcrops.name)
        tap(R.string.place_here)
        see(R.string.coordinates)
        tap(R.string.save)
        see(words(R.string.first_count, 1, 5))
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = data.outcrops.name)
        tap(R.string.attribute_table)
        see("D001")
        tap(R.string.back)
        see(R.string.map_layers)
        tap(R.string.back)
        see(words(R.string.first_count, 2, 5))
        tap(words(R.string.first_count, 2, 5))
        tap(R.string.first_export)
        shot("three-done")
        tap(R.string.first_delete)
        shot("delete")
        tap(R.string.delete)
        see(R.string.projects_empty_title)
        check(graph.firstSteps.project == null)
    }

    private fun folderOf(project: String) = File(File(projects, ProjectFormat.PROJECTS), project)

    /** Renamed and deleted among the files, as the manual says for any project: the sample is still known, then can be made again. */
    @Test
    fun sampleRenamedAndDeletedAmongTheFiles() {
        val data = SampleData(look.chinese)
        val renamed = if (look.chinese) "练手" else "Practice"
        open()
        tap(R.string.first_try)
        see(R.string.first_title, seconds = 60)
        back()
        tap(R.string.map_leave)
        // The map has the project's name on it too, and closes the project a moment later: renamed only once home is there.
        see(R.string.project_new)
        see(data.project)
        // Among the files the folder alone is renamed, and home still shows the project: its file takes the name as well.
        tap(R.string.files)
        tap(ProjectFormat.PROJECTS)
        tap(R.string.files_more, beside = data.project)
        tap(R.string.files_rename)
        type(R.string.files_name, renamed)
        shot("rename-typing")
        tap(R.string.files_rename)
        see(renamed)
        open()
        see(renamed)
        tap(R.string.settings)
        scrollTo(words(R.string.first_sample_there, renamed))
        shot("renamed")
        act(FileActions.DELETE, """{"path": "${folderOf(renamed).path}"}""")
        open()
        see(R.string.first_try)
        tap(R.string.settings)
        scrollTo(R.string.first_sample_body)
        shot("can-be-made-again")
    }
}
