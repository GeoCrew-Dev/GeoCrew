package org.geocrew.android.walk.ai

import org.geocrew.android.Aloud
import org.geocrew.android.R
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.After
import org.junit.Test

/** Speaking to the app: who listens and what is read out, where the sound goes, words for the assistant, and points noted one after another. The emulator hears nothing: what is said is given to it. */
class SpeakingWalk : Walk() {
    @After
    fun away() {
        graph.speech.instead = null
        graph.speech.use(null)
        graph.speech.read(Aloud.NOTHING)
    }

    private fun says(chinese: String, english: String) {
        graph.speech.instead = { if (look.chinese) chinese else english }
    }

    @Test
    fun pointsOneAfterAnother() {
        says("灰岩，倾向120，倾角35，节理发育", "limestone, dip direction 120, dip 35, many joints")
        val sample = Sample(look.chinese).also { it.make(this) }
        open()
        tap(R.string.settings)
        tap(R.string.speech)
        shot("settings")
        tap(R.string.speech_service)
        type(R.string.ai_model_address, "https://ai.example.com/v1")
        shot("own-service")
        hideKeyboard()
        tap(R.string.cancel)
        tap(R.string.back)

        open(sample.project)
        Phone.standAt(Sample.LONGITUDE + 0.004, Sample.LATITUDE + 0.004)
        tap(R.string.map_menu)
        tap(R.string.menu_edit)
        tap(R.string.spoken_title)
        see(R.string.spoken_how)
        shot("how")
        // The first time, where the sound goes is said; the emulator has the permission. What was agreed to in one look is in the next.
        if (!graph.speech.ready) {
            tap(R.string.spoken_hold)
            see(R.string.ai_agree)
            shot("where-it-goes")
            tap(R.string.ai_agree)
            gone(R.string.ai_agree)
        }
        // A tap begins, and another ends: as with a screen reader.
        tap(R.string.spoken_hold)
        see(R.string.speech_end)
        shot("listening")
        tap(R.string.speech_end)
        until("the point to be read back", 45) { showsPart("120") && showsPart("35") && showsPart(if (look.chinese) "节理发育" else "many joints") }
        shot("read-back")
        says("撤销", "undo")
        tap(R.string.spoken_hold)
        tap(R.string.speech_end)
        until("it to be taken away") { showsPart(words(R.string.spoken_undone, "D025")) }
        shot("taken-away")
        says("倾向东南，倾角40", "dip direction southeast, dip 40")
        tap(R.string.spoken_hold)
        tap(R.string.speech_end)
        until("what was not clear to be said", 45) { showsPart("40") }
        shot("not-clear")
        says("结束", "stop")
        tap(R.string.spoken_hold)
        tap(R.string.speech_end)
        see(R.string.map_menu)
        gone(R.string.spoken_title)
        see(R.string.save)
    }

    @Test
    fun wordsForTheAssistant() {
        says("泉点有几个", "how many springs are there")
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        tap(R.string.map_ai)
        if (!graph.speech.ready) {
            tap(R.string.speech_hold)
            tap(R.string.ai_agree)
            gone(R.string.ai_agree)
        }
        tap(R.string.speech_hold)
        shot("listening")
        tap(R.string.speech_end)
        until("the words in the field") { showsPart(if (look.chinese) "泉点有几个" else "how many springs are there") }
        shot("heard")
    }
}
