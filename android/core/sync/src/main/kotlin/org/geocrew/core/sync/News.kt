package org.geocrew.core.sync

import java.time.Instant

/** What of the team is told in a notification while the app is not in front. */
enum class NewsKind {
    /** Someone calls for help. */
    HELP,

    /** Someone out on their own is past the time they said. */
    LATE,

    /** The user is out, and past the time they said themselves. */
    BACK,

    /** A roll call waits for the user; told again once its time is up. */
    ROLL,

    /** The user's own roll call is due, and [News.count] have not answered. */
    MISSING,

    /** A message names the user. */
    MENTION,

    /** A direct message. */
    DIRECT,

    /** A task was given to the user, or changed before they started on it. */
    TASK,

    /** What the user collected was returned to them; [News.count] features now wait to be completed. */
    RETURNED,

    /** Someone signed in as the user on another device. */
    DEVICE,

    /** A code was made that signs whoever has it in as the user. */
    CODE,
}

/**
 * One thing to tell. Of those with the same [about] only the last stands:
 * a call, a task, or a channel with its newest message. [key] says what has
 * been told once: the same again is no news. [by] is a member, [text] what
 * they wrote, [count] how many people or features it is about.
 */
data class News(val kind: NewsKind, val about: String, val key: String, val by: String, val text: String, val at: Instant, val channel: String? = null, val due: Instant? = null, val count: Int = 0) {
    companion object {
        fun aboutCall(id: String) = "call:$id"

        fun aboutTask(id: String) = "task:$id"

        /** All that was returned to the user, in one. */
        const val ABOUT_REVIEWS = "reviews"

        fun aboutChannel(id: String) = "channel:$id"

        /** That [d] signed in as [me]: it stands until looked at, whatever comes after. */
        fun of(d: NewDevice, me: String) = News(NewsKind.DEVICE, "device:${d.id}", "device:${d.id}", me, d.name, d.at)

        /** That a code was made; the last one is the only one that works. */
        fun of(c: NewCode) = News(NewsKind.CODE, "transfer-code", "transfer-code:${c.until}", c.by, "", Instant.now(), due = c.until)

        /** What call [c] has to tell [me]; null when it is over, answered, or none of their business. */
        fun of(c: TeamCall, me: String): News? {
            if (!c.open) return null
            val mine = c.by == me
            val due = c.late != null
            fun news(kind: NewsKind, key: String, count: Int = 0) = News(kind, aboutCall(c.id), "$key:${c.id}", c.by, c.text, c.late ?: c.made, due = c.due, count = count)
            return when (c.kind) {
                CallKind.HELP -> if (mine || c.answerOf(me)?.state in setOf(CallAnswers.COMING, CallAnswers.CANNOT)) null else news(NewsKind.HELP, "help")
                CallKind.OUTING -> if (!due) null else news(if (mine) NewsKind.BACK else NewsKind.LATE, "late")
                CallKind.ROLL -> when {
                    mine -> if (due && c.waiting.isNotEmpty()) news(NewsKind.MISSING, "missing", c.waiting.size) else null
                    me in c.waiting -> news(NewsKind.ROLL, if (due) "roll-due" else "roll")
                    else -> null
                }
            }
        }

        /** What message [m] has to tell [me], in a [direct] message or a channel; a call is told by [of] it. */
        fun of(m: Message, me: String, direct: Boolean): News? {
            if (m.deleted || m.author == me || m.call != null) return null
            val kind = if (direct) NewsKind.DIRECT else if (me in m.mentions) NewsKind.MENTION else return null
            return News(kind, aboutChannel(m.channel), m.id, m.author, m.text, m.at, channel = m.channel)
        }

        /**
         * What reviews [fresh], read just now, have to tell [me]: the last of
         * those that return what they collected; null when none does. [all] of
         * theirs are returned now. Their own word on it is no news to them.
         */
        fun of(fresh: List<Review>, me: String, all: Int): News? {
            val r = fresh.lastOrNull { it.owner == me && it.state == ReviewState.RETURNED && it.verdict != null && it.verdict.by != me } ?: return null
            val v = r.verdict!!
            return News(NewsKind.RETURNED, ABOUT_REVIEWS, "review:${r.row}:${r.seq}", v.by, v.note, v.at, count = all)
        }

        /** What task [t] has to tell [me]: given to them by another, and not seen as it is now. */
        fun of(t: TeamTask, me: String): News? {
            if (!t.openFor(me) || t.by == me || t.of(me)?.step != TaskStep.SENT) return null
            return News(NewsKind.TASK, aboutTask(t.id), "task:${t.id}:${t.version}", t.by, t.text, t.at, due = t.due)
        }
    }
}
