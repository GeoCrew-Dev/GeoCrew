package org.geocrew.android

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
