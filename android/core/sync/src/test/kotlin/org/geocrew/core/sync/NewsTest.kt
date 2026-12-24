package org.geocrew.core.sync

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class NewsTest {
    private val at = Instant.parse("2026-12-24T08:00:00Z")

    private fun call(kind: CallKind, by: String = "a", late: Instant? = null, ended: Instant? = null, answers: List<CallAnswer> = emptyList(), waiting: List<String> = emptyList()) =
        TeamCall("c1", 7, kind, by, "沟口", at, at.plusSeconds(600), late, ended, null, null, answers, waiting)

    private fun kind(c: TeamCall) = News.of(c, "me")?.kind

    @Test
    fun helpIsToldUntilTheUserSaysWhatTheyDo() {
        assertEquals(NewsKind.HELP, kind(call(CallKind.HELP)))
        // Seen is only that a phone showed it.
        assertEquals(NewsKind.HELP, kind(call(CallKind.HELP, answers = listOf(CallAnswer("me", CallAnswers.SEEN, at)))))
        assertNull(kind(call(CallKind.HELP, answers = listOf(CallAnswer("me", CallAnswers.COMING, at)))))
        assertNull(kind(call(CallKind.HELP, answers = listOf(CallAnswer("me", CallAnswers.CANNOT, at)))))
        assertNull(kind(call(CallKind.HELP, by = "me")))
        assertNull(kind(call(CallKind.HELP, ended = at)))
    }

    @Test
    fun someoneOutIsToldOnlyOnceLate() {
        assertNull(kind(call(CallKind.OUTING)))
        assertEquals(NewsKind.LATE, kind(call(CallKind.OUTING, late = at)))
        // To the one who is out it is another thing to do.
        assertEquals(NewsKind.BACK, kind(call(CallKind.OUTING, by = "me", late = at)))
        assertNull(kind(call(CallKind.OUTING, late = at, ended = at)))
    }

    @Test
    fun aRollCallIsToldTwiceToWhoHasNotAnsweredAndItsEndToWhoCalled() {
        val first = News.of(call(CallKind.ROLL, waiting = listOf("me", "b")), "me")!!
        val due = News.of(call(CallKind.ROLL, waiting = listOf("me", "b"), late = at), "me")!!
        assertEquals(NewsKind.ROLL to NewsKind.ROLL, first.kind to due.kind)
        assertNotEquals(first.key, due.key)
        // The second takes the place of the first.
        assertEquals(first.about, due.about)
        assertNull(kind(call(CallKind.ROLL, waiting = listOf("b"))))
        assertNull(kind(call(CallKind.ROLL, by = "me", waiting = listOf("b"))))
        assertEquals(1, News.of(call(CallKind.ROLL, by = "me", waiting = listOf("b"), late = at), "me")!!.waiting)
        assertNull(kind(call(CallKind.ROLL, by = "me", late = at)))
    }

    @Test
    fun ofMessagesOnlyThoseToTheUser() {
        val m = Message("m1", 9, "lobby", "a", at, "收工了")
        assertNull(News.of(m, "me", direct = false))
        assertEquals(NewsKind.MENTION, News.of(m.copy(mentions = listOf("b", "me")), "me", direct = false)?.kind)
        assertEquals(NewsKind.DIRECT, News.of(m, "me", direct = true)?.kind)
        assertNull(News.of(m.copy(author = "me"), "me", direct = true))
        assertNull(News.of(m.copy(deleted = true), "me", direct = true))
        // A call for help in the lobby is not told twice, as a message too.
        assertNull(News.of(m.copy(mentions = listOf("me"), call = call(CallKind.HELP)), "me", direct = false))
    }

    @Test
    fun aTaskIsToldAnewWhenItChangedBeforeItWasSeen() {
        val t = TeamTask("t1", 3, 1, "a", at, "拍照", null, null, null, cancelled = false, canEdit = false, assignees = listOf(TaskAssignee("me", TaskStep.SENT, null)))
        val first = News.of(t, "me")!!
        assertNotEquals(first.key, News.of(t.copy(version = 2), "me")!!.key)
        assertNull(News.of(t.copy(assignees = listOf(TaskAssignee("me", TaskStep.SEEN, at))), "me"))
        assertNull(News.of(t.copy(cancelled = true), "me"))
        assertNull(News.of(t.copy(by = "me"), "me"))
        assertNull(News.of(t.copy(assignees = listOf(TaskAssignee("b", TaskStep.SENT, null))), "me"))
    }
}
