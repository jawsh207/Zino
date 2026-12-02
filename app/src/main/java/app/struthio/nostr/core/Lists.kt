/*
 * Your lists of people and of topics (NIP-51), read as feeds. A follow set (kind 30000) is a named
 * group of people; an interest set (kind 30015) is a named group of hashtags; the interests list
 * (kind 10015) holds the hashtags you follow. Each can keep some entries private, encrypted to
 * yourself in its content. Zino writes only public entries and leaves the private ones as they are.
 */
package app.struthio.nostr.core

/**
 * One list as a feed: its kind and `d` tag (blank for the interests list), the title to show, and
 * the people and hashtags in it, public and private together.
 */
data class UserList(val kind: Int, val d: String, val title: String, val people: List<String>, val hashtags: List<String>) {
    /** How Zino tells lists apart, the same way as an `a` tag does. */
    val key: String get() = "$kind:$d"
}

/**
 * Reads a list from its event and, if they could be opened, its private entries. The title is
 * the `title` tag, or the older `name` tag, or the `d` tag when it has neither.
 */
fun parseList(event: Event, private: Tags = emptyList()): UserList {
    val all = event.tags + private
    val d = event.tags.value("d").orEmpty()
    val title = event.tags.value("title")?.trim()?.takeIf { it.isNotEmpty() }
        ?: event.tags.value("name")?.trim()?.takeIf { it.isNotEmpty() }
        ?: d
    return UserList(
        event.kind,
        d,
        title,
        all.values("p").filter(Hex::isKey).distinct(),
        all.values("t").map { it.trim().removePrefix("#").lowercase() }.filter { it.isNotEmpty() }.distinct(),
    )
}

/**
 * Tags for a list after adding or removing one public entry, keeping every other tag (title,
 * description, entries) where it was.
 */
fun withEntry(tags: Tags, name: String, value: String, add: Boolean): Tags {
    val rest = tags.filterNot { it.size >= 2 && it[0] == name && it[1] == value }
    return if (add) rest + listOf(listOf(name, value)) else rest
}
