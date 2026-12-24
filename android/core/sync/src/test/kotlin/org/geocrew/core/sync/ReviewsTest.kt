package org.geocrew.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class ReviewsTest {
    private val asked = mutableListOf<Triple<String, String, String?>>()

    private fun client(answer: String) = ReviewClient { method, path, _, body ->
        asked += Triple(method, path, body)
        Reply(200, answer)
    }

    private fun review(row: String, seq: Int, state: String, note: String? = null) =
        """{"layer": "l1", "row": "$row", "seq": $seq, "state": "$state", "verdict": ${note?.let { """{"state": "returned", "note": "$it", "by": "m1", "at": "2026-12-24T03:00:00Z"}""" } ?: "null"}}"""

    @Test
    fun readsAPageAndKeepsIt() {
        val page = client("""{"layers": ["l1"], "reviews": [${review("r1", 3, "pending", "缺产状")}, ${review("r2", 4, "passed")}], "seq": 5, "more": true}""").changes("w 1", "t", 2)
        assertEquals("GET" to "/api/v1/workspaces/w%201/reviews?after=2", asked.single().let { it.first to it.second })
        // Changed since it was returned: what was said stays.
        assertEquals(ReviewState.PENDING to "缺产状", page.reviews[0].let { it.state to it.verdict?.note })
        assertNull(page.reviews[1].verdict)
        assertEquals(true, page.more)
        val book = ReviewBook().with(page)
        assertEquals(book, ReviewBook.of(Json.parseToJsonElement(book.json().toString()).jsonObject))
    }

    @Test
    fun marksRowsAsTheReviewerSawThem() {
        val marked = client("""{"reviews": [${review("r1", 6, "returned", "缺产状")}], "refused": [{"layer": "l1", "row": "r2", "error": "changed"}], "seq": 6}""")
            .mark("w1", "t", ReviewState.RETURNED, "缺产状", 41, listOf("l1" to "r1", "l1" to "r2"))
        assertEquals("""{"state":"returned","note":"缺产状","base_seq":41,"rows":[{"layer":"l1","row":"r1"},{"layer":"l1","row":"r2"}]}""", asked.single().third)
        assertEquals(mapOf("r2" to "changed"), marked.refused)
        // Own marks do not count as having read up to there: another's review may lie between.
        val book = ReviewBook(seq = 3).with(marked.reviews)
        assertEquals(3, book.seq)
        assertEquals(ReviewState.RETURNED, book.reviews["r1"]?.state)
    }

    @Test
    fun aLateAnswerDoesNotGoBackBehindWhatCameMeanwhile() {
        fun one(seq: Int, state: String) = Review.of(Json.parseToJsonElement(review("r1", seq, state)).jsonObject)!!
        val book = ReviewBook(seq = 9, reviews = mapOf("r1" to one(9, "pending")))
        assertEquals(ReviewState.PENDING, book.with(listOf(one(8, "passed"))).reviews["r1"]?.state)
    }

    @Test
    fun aStateOfANewerServerIsStillToBeLookedAt() = assertEquals(ReviewState.PENDING, ReviewState.of("checked twice"))
}
