package org.geocrew.android.walk.ai

import org.geocrew.android.R
import org.geocrew.android.walk.FakeModel
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.ai.Trust
import org.junit.After
import org.junit.Test

/** The conversation with the assistant: where the words go, the card before anything is done, questions about the data, a reply stopped, broken off and asked for again, and the models. */
class AssistantWalk : Walk() {
    private val model = FakeModel()

    @After
    fun away() {
        model.close()
        graph.ai.set("", "", "")
        graph.ai.agree("")
        graph.settings.changeTrust(Trust.ASK)
    }

    private fun sampleWithModel(agreed: Boolean = true): Sample {
        graph.ai.set(model.address, "walk-1", "no-key")
        graph.ai.agree(if (agreed) graph.ai.agreement else "")
        return Sample(look.chinese).also { it.make(this) }.also { open(it.project) }
    }

    private fun ask(chinese: String, english: String) {
        type(R.string.ai_ask, if (look.chinese) chinese else english)
        hideKeyboard()
        tap(R.string.ai_send)
    }

    @Test
    fun makesALayer() {
        val name = if (look.chinese) "泉点" else "Springs"
        model.calls("layer.create" to """{"name": "$name", "template": "field-point", "language": "${if (look.chinese) "zh" else "en"}"}""")
        sampleWithModel(agreed = false)
        tap(R.string.map_ai)
        see(R.string.ai_for_example)
        shot("empty")
        type(R.string.ai_ask, if (look.chinese) "建一个泉点图层" else "Make a layer for springs")
        shot("asking")
        // Reached with the keyboard up, as it is after typing.
        tap(R.string.ai_send)
        see(R.string.ai_agree)
        shot("where-it-goes")
        tap(R.string.ai_agree)
        see(R.string.ai_will_do)
        hideKeyboard()
        shot("card")
        tap(R.string.ai_run)
        see(R.string.ai_done)
        shot("done")
        tap(R.string.close)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see(name)
    }

    /** Questions about the data: counted, named and put in order on the phone, seen on the map and in the table; what was found is not sent. */
    @Test
    fun asksAboutTheData() {
        val (name, dip) = if (look.chinese) "点名" to "倾角" else "Name" to "Dip"
        val sample = sampleWithModel()
        val steep = """{"layer": "${sample.points}", "where": [{"field": "$dip", "is": ">", "value": "60"}], "order": "$dip", "down": true, "take": 3}"""
        model.calls("data.query" to steep)
        tap(R.string.map_ai)
        ask("倾角大于 60 的有几个，最陡的在哪", "How many dip over 60, and where is the steepest")
        // Of the 23 with a dip, 7 are over 60; the steepest, 84 degrees, is the twentieth (worked out by hand from Sample).
        see(counted(R.plurals.ai_answer_count, 7))
        see("${sample.points} · $dip > 60")
        see("$dip 84")
        shot("answer")
        tap("D020")
        see(name)
        see("D020")
        shot("on-the-map")

        // Asked from the feature's own page, the model is told which one, not what is in it; imported features are of a day not known.
        model.calls("data.query" to """{"layer": "${sample.points}", "made": "today"}""")
        tap(R.string.map_ai)
        ask("今天采了几个露头", "How many outcrops today")
        see(counted(R.plurals.ai_answer_undated, 24))
        shot("today")
        val told = model.asked.last().toString()
        check("fid 20 of layer" in told) { "the selected feature was not told" }
        check(model.asked.none { "D020" in it.toString() }) { "what was found was sent to the model" }

        // The conversation goes on where it was; the answer of before is still there.
        scrollTo("${sample.points} · $dip > 60")
        tap(R.string.ai_answer_table)
        scrollTo("D020")
        see(counted(R.plurals.files_picked, 7))
        shot("in-the-table")
    }

    /** Where the phone is, which way it points and the pressure: shown, and not sent to the model. */
    @Test
    fun readsThePhone() {
        sampleWithModel()
        Phone.standAt(Sample.LONGITUDE + 0.004, Sample.LATITUDE + 0.004)
        model.calls("phone.read" to """{"what": ["position", "heading", "pressure"]}""")
        tap(R.string.map_ai)
        ask("我现在在哪，朝哪边", "Where am I, and which way do I face")
        see(R.string.ai_reading_heading, seconds = 45)
        see(R.string.ai_reading_accuracy)
        shot("readings")
        model.says("OK")
        ask("好的", "Thanks")
        see("OK")
        check(model.asked.none { String.format(java.util.Locale.ROOT, "%.4f", Sample.LONGITUDE + 0.004) in it.toString() }) { "where the phone is was sent to the model" }
    }

    /** A reply seen as it is written, stopped, broken off and asked for again; the phone turned dark in the middle; then all forgotten. */
    @Test
    fun aReplyStoppedAndAskedForAgain() {
        val long = if (look.chinese) "可以这样记：先看层理，再量产状，最后拍照。".repeat(6) else "You could note the bedding first, then measure it, then take a photo. ".repeat(4)
        val start = long.take(9)
        sampleWithModel()
        tap(R.string.map_ai)
        model.says(long, slowly = true)
        ask("怎么记一个露头", "How do I note an outcrop")
        until("the first words", 20) { showsPart(start) }
        see(R.string.ai_writing)
        shot("writing")
        dark(!look.dark)
        until("the words after the colours changed") { showsPart(start) }
        dark(look.dark)
        tap(R.string.ai_stop)
        see(R.string.ai_stopped)
        shot("stopped")
        model.says(long, breaksOff = true)
        tap(R.string.ai_retry)
        see(R.string.ai_broke_off)
        shot("broke-off")
        model.says(if (look.chinese) "先看层理。" else "Look at the bedding first.")
        tap(R.string.ai_retry)
        see(if (look.chinese) "先看层理。" else "Look at the bedding first.")
        gone(R.string.ai_retry)
        // Still there when the page is opened again.
        tap(R.string.close)
        reopen()
        tap(R.string.map_ai)
        see(if (look.chinese) "先看层理。" else "Look at the bedding first.")
        tap(R.string.ai_clear)
        shot("clear")
        tap(R.string.ai_clear)
        see(R.string.ai_for_example)
    }

    /** Small things done without asking, once the user has said so, and undone; asked about as ever when the model and the app do not read the same. */
    @Test
    fun smallThingsWithoutAsking() {
        val sample = sampleWithModel()
        val dip = if (look.chinese) "倾角" else "Dip"
        val hide = "layer.display" to """{"layer": "${sample.points}", "visible": false}"""
        tap(R.string.map_ai)
        model.calls(hide)
        ask("隐藏${sample.points}", "hide ${sample.points}")
        // As the app comes, a card first.
        see(R.string.ai_will_do)
        tap(R.string.cancel)
        tap(R.string.close)
        tap(R.string.map_leave)
        see(R.string.project_new)
        tap(R.string.settings)
        tap(R.string.ai_trust)
        shot("how-much")
        tap(R.string.ai_trust_small)
        shot("small-things")
        tap(R.string.ok)
        see(R.string.ai_trust_small)
        tap(R.string.back)

        open(sample.project)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        see(R.string.coordinates)
        tap(R.string.close)
        tap(R.string.map_ai)
        model.calls(hide)
        ask("隐藏${sample.points}", "hide ${sample.points}")
        see(R.string.ai_alone_done)
        see(words(R.string.ai_alone_hidden, sample.points))
        shot("hidden")
        tap(R.string.ai_alone_undo)
        see(R.string.ai_alone_undone)
        shot("undone")
        // The model takes it the wrong way round: the app does not read that in the words, so it asks.
        model.calls("layer.display" to """{"layer": "${sample.points}", "visible": true}""")
        ask("隐藏${sample.points}", "hide ${sample.points}")
        see(R.string.ai_will_do)
        shot("not-the-same")
        tap(R.string.cancel)
        tap(R.string.close)

        // A value of the point that is open on the map.
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        see(R.string.coordinates)
        model.calls("feature.values" to """{"layer": "${sample.points}", "fid": 1, "values": {"$dip": 35}}""")
        tap(R.string.map_ai)
        ask("倾角改成35", "set dip to 35")
        see(R.string.ai_alone_done)
        until("the point and its value before and after") { showsPart(sample.points + " ") && showsPart(words(R.string.ai_alone_value, dip, "15", "35")) }
        shot("a-value")
        tap(R.string.ai_alone_undo)
        see(R.string.ai_alone_undone)
    }

    /** Several models, each with how much it takes and how hard it thinks. */
    @Test
    fun models() {
        sampleWithModel()
        tap(R.string.map_ai)
        tap(R.string.ai_pick_model)
        shot("pick")
        tap(R.string.ai_effort_high)
        see("walk-1 · " + words(R.string.ai_effort_high))
        model.says("OK")
        ask("你好", "Hello")
        see("OK")
        check("\"reasoning_effort\":\"high\"" in model.asked.last().toString()) { "how hard to think was not sent" }
        tap(R.string.ai_pick_model)
        tap(R.string.ai_model_title)
        shot("models")
        tap(R.string.ai_model_add)
        type(R.string.ai_model_address, model.address)
        type(R.string.ai_model_name, "walk-2")
        type(R.string.ai_model_key, "none")
        hideKeyboard()
        tap(R.string.ai_model_more)
        type(R.string.ai_model_context, "8000")
        type(R.string.ai_model_reply, "9000")
        see(words(R.string.ai_model_between, 500, 4000))
        shot("too-long-an-answer")
        type(R.string.ai_model_reply, "1000")
        hideKeyboard()
        tap(R.string.ai_effort_add)
        type(R.string.ai_effort_name, if (look.chinese) "不想" else "None")
        type(R.string.ai_effort_extra, """{"enable_thinking": false}""")
        shot("a-level")
        hideKeyboard()
        tap(R.string.ok)
        scrollTo(R.string.ai_effort_add)
        shot("more")
        tap(R.string.save)
        see("walk-2")
        shot("with-the-second")
    }
}
