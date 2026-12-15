package org.geocrew.android

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * The teammates a message @-mentions (protocol v1 11.3): of those picked
 * from the list while writing it ([picked], nickname to member id), the ones
 * whose @nickname is still in [text], followed by a space or the end. A name
 * typed by hand, or a pick whose @name was rubbed out, mentions no one.
 */
internal fun mentionsIn(text: String, picked: Map<String, String>): List<String> =
    picked.filter { (name, _) -> Regex("@" + Regex.escape(name) + "(?=\\s|$)").containsMatchIn(text) }.values.distinct()

/** [text] with "@[name] " added where the writing goes on: after a space, or with one put before it. */
internal fun withMention(text: String, name: String): String =
    (if (text.isEmpty() || text.last().isWhitespace()) text else "$text ") + "@$name "

/** [text] in the box, the cursor after its last letter, where the writing goes on. */
internal fun typedToEnd(text: String): TextFieldValue = TextFieldValue(text, TextRange(text.length))

/**
 * [value] with "@[name] " added after its last letter ([withMention]), kept to [limit] letters, and the cursor at the
 * end: wherever the cursor was, or whatever was picked out, the writing goes on after the name.
 */
internal fun withMentionAtEnd(value: TextFieldValue, name: String, limit: Int = 2000): TextFieldValue =
    typedToEnd(withMention(value.text, name).take(limit))
