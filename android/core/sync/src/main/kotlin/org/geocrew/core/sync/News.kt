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

    /** The user's own roll call is due, and [News.waiting] have not answered. */
    MISSING,

    /** A message names the user. */
    MENTION,

    /** A direct message. */
    DIRECT,

    /** A task was given to the user, or changed before they started on it. */
    TASK,
}

/**
 * One thing to tell. Of those with the same [about] only the last stands:
 * a call, a task, or a channel with its newest message. [key] says what has
 * been told once: the same again is no news. [by] is a member, [text] what
 * they wrote.
 */
data class News(val kind: NewsKind, val about: String, val key: String, val by: String, val text: String, val at: Instant, val channel: String? = null, val due: Instant? = null, val waiting: Int = 0) {
    companion object {
        fun aboutCall(id: String) = "call:$id"

        fun aboutTask(id: String) = "task:$id"

        fun aboutChannel(id: String) = "channel:$id"

        /** What call [c] has to tell [me]; null when it is over, answered, or none of their business. */
        fun of(c: TeamCall, me: String): News? {
            if (!c.open) return null
            val mine = c.by == me
            val due = c.late != null
            fun news(kind: NewsKind, key: String, waiting: Int = 0) = News(kind, aboutCall(c.id), "$key:${c.id}", c.by, c.text, c.late ?: c.made, due = c.due, waiting = waiting)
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

        /** What task [t] has to tell [me]: given to them by another, and not seen as it is now. */
        fun of(t: TeamTask, me: String): News? {
            if (!t.openFor(me) || t.by == me || t.of(me)?.step != TaskStep.SENT) return null
            return News(NewsKind.TASK, aboutTask(t.id), "task:${t.id}:${t.version}", t.by, t.text, t.at, due = t.due)
        }
    }
}
