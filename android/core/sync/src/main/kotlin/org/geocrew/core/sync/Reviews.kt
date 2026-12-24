package org.geocrew.core.sync

import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

// Reviews (protocol v1 section 15): where the rows of the layers under review stand.

/** The most characters a reviewer's note has, and the most rows marked at once (15.3). */
const val MAX_REVIEW_NOTE = 2000
const val MAX_REVIEW_ROWS = 200

/** Where a row stands; one without a review is [PENDING]. */
enum class ReviewState(val wire: String) {
    PENDING("pending"), PASSED("passed"), RETURNED("returned");

    companion object {
        /** A state a newer server adds is still to be looked at here. */
        fun of(wire: String?): ReviewState = entries.firstOrNull { it.wire == wire } ?: PENDING
    }
}

/** What the last reviewer said of a row. */
data class Verdict(val state: ReviewState, val note: String, val by: String, val at: Instant)

/** Where row [row] of layer [layer] stands now; [verdict] stays when it changed since. [owner] collected it, null when the server does not say. */
data class Review(val layer: String, val row: String, val seq: Long, val state: ReviewState, val verdict: Verdict?, val owner: String? = null) {
    fun json(): JsonObject = buildJsonObject {
        put("layer", layer)
        put("row", row)
        owner?.let { put("owner", it) }
        put("seq", seq)
        put("state", state.wire)
        verdict?.let { v -> put("verdict", buildJsonObject { put("state", v.state.wire); put("note", v.note); put("by", v.by); put("at", v.at.toString()) }) }
    }

    companion object {
        fun of(o: JsonObject): Review? {
            val v = o["verdict"] as? JsonObject
            return Review(
                o.text("layer") ?: return null, o.text("row") ?: return null, o.long("seq"), ReviewState.of(o.text("state")),
                v?.let { Verdict(ReviewState.of(it.text("state")), it.text("note").orEmpty(), it.text("by").orEmpty(), time(it.text("at")) ?: Instant.EPOCH) },
                o.text("owner"),
            )
        }
    }
}

/** A page of what changed after a seq (15.4), with all the [layers] under review. */
data class ReviewPage(val layers: List<String>, val reviews: List<Review>, val seq: Long, val more: Boolean)

/** What marking rows came to: those marked, and those not, by row, with why. */
data class Marked(val reviews: List<Review>, val refused: Map<String, String>)

/** The calls of protocol v1 section 15. */
class ReviewClient(private val transport: Transport) {
    private fun reviews(workspace: String) = "/api/v1/workspaces/${segment(workspace)}/reviews"

    fun changes(workspace: String, token: String, after: Long): ReviewPage {
        val o = call("GET", reviews(workspace) + "?after=$after", token, null)
        return ReviewPage(strings(o["layers"]), reviewsIn(o), o.long("seq"), (o["more"] as? JsonPrimitive)?.booleanOrNull == true)
    }

    /** Marks [rows] (layer and row ids) as [state], as the caller saw them having pulled up to [baseSeq]. */
    fun mark(workspace: String, token: String, state: ReviewState, note: String, baseSeq: Long, rows: List<Pair<String, String>>): Marked {
        val o = call("POST", reviews(workspace), token, buildJsonObject {
            put("state", state.wire)
            if (note.isNotEmpty()) put("note", note)
            put("base_seq", baseSeq)
            putJsonArray("rows") { for ((layer, row) in rows) addJsonObject { put("layer", layer); put("row", row) } }
        })
        val refused = (o["refused"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.associate { it.text("row").orEmpty() to it.text("error").orEmpty() }
        return Marked(reviewsIn(o), refused)
    }

    /** Puts [layer] under review, or no longer (the leader): the layers under review now. */
    fun setLayer(workspace: String, token: String, layer: String, on: Boolean): List<String> =
        strings(call("PUT", reviews(workspace) + "/layers/${segment(layer)}", token, buildJsonObject { put("on", on) })["layers"])

    private fun reviewsIn(o: JsonObject) = (o["reviews"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(Review::of) }

    private fun call(method: String, path: String, token: String?, body: JsonObject?): JsonObject =
        transport.ask(method, path, token, body) as? JsonObject ?: throw IOException("the server's answer is not a JSON object")
}

/** The reviews as the phone keeps them: up to [seq], by row. */
data class ReviewBook(val seq: Long = 0, val layers: List<String> = emptyList(), val reviews: Map<String, Review> = emptyMap()) {
    /** With [page] of what changed taken in. */
    fun with(page: ReviewPage): ReviewBook = ReviewBook(maxOf(seq, page.seq), page.layers, reviews + page.reviews.associateBy { it.row })

    /** With [marked] of the user's own taken in, but not as read up to there: others' may lie between. */
    fun with(marked: List<Review>): ReviewBook = copy(reviews = reviews + marked.filter { m -> reviews[m.row]?.let { it.seq > m.seq } != true }.associateBy { it.row })

    fun json(): JsonObject = buildJsonObject {
        put("seq", seq)
        putJsonArray("layers") { layers.forEach { add(it) } }
        putJsonArray("reviews") { reviews.values.forEach { add(it.json()) } }
    }

    companion object {
        fun of(o: JsonObject?): ReviewBook {
            o ?: return ReviewBook()
            return ReviewBook(o.long("seq"), strings(o["layers"]), (o["reviews"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(Review::of) }.associateBy { it.row })
        }
    }
}

private fun strings(e: Any?): List<String> = (e as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0
private fun time(s: String?): Instant? = s?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
