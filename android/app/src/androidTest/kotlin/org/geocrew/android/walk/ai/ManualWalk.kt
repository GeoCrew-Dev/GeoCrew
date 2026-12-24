package org.geocrew.android.walk.ai

import org.geocrew.android.Manuals
import org.geocrew.android.R
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.files.manual.Help
import org.junit.Test

/** The user manual in the app: its chapters, a search, a link, and a page's "?" with something typed on the page. */
class ManualWalk : Walk() {
    private val manual by lazy { Manuals.of(Phone.context, if (look.chinese) "zh" else "en") }

    // What the section a page's "?" opens is called, in the language of this look.
    private fun title(help: Help): String = Manuals.place(Phone.context, help).let { (c, s) -> manual.chapter(c)!!.sections[s].title }

    @Test
    fun readAndSearch() {
        open()
        tap(R.string.settings)
        tap(R.string.manual)
        val chapter = manual.chapter(8)!!
        see(manual.chapter(1)!!.title)
        shot("chapters")
        tap(chapter.title)
        see(chapter.sections[1].title)
        shot("chapter")
        tap(R.string.manual_sections)
        shot("sections")
        tap(title(Help.EXPORT))
        gone(chapter.sections[1].title)
        shot("a-table")
        tap(R.string.files_search)
        type(R.string.manual_search_hint, if (look.chinese) "产状" else "dip direction")
        // What was found says the chapter it is in.
        until("something found") { manual.chapters.any { shows(it.title) } }
        shot("found")
        // What was found can be reached with the keyboard up.
        tap(title(Help.ATTITUDE))
        gone(R.string.manual_search_hint)
        see(title(Help.ATTITUDE))
        shot("section-found")
        back()
        see(chapter.title)
        back()
        see(R.string.manual)
    }

    @Test
    fun helpWhileFillingIn() {
        open(Sample(look.chinese).also { it.make(this) }.project)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        val typed = if (look.chinese) "写到一半" else "Half written"
        type(if (look.chinese) "描述" else "Description", typed)
        hideKeyboard()
        tap(R.string.manual_help)
        see(title(Help.FORM))
        shot("about-the-form")
        tap(R.string.close)
        see(typed)
        tap(R.string.close)
        tap(R.string.map_menu)
        tap(R.string.menu_measure)
        tap(R.string.manual_help)
        see(title(Help.MEASURING))
        shot("about-measuring")
    }
}
