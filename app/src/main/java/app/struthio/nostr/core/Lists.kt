/*
 * Your lists of people and of topics (NIP-51), read as feeds. A follow set (kind 30000) is a named
 * group of people; an interest set (kind 30015) is a named group of hashtags; the interests list
 * (kind 10015) holds the hashtags you follow. A follow pack (kind 39089) is a follow set made to be
 * shared; Zino reads other people's but doesn't make them. Each can keep some entries private, encrypted to
 * yourself in its content. Zino writes only public entries and leaves the private ones as they are.
 */
package app.struthio.nostr.core

/**
 * One list as a feed: its kind and `d` tag (blank for the interests list), the title to show, the
 * people and hashtags in it, public and private together, and who made it. [hidden] names the
 * entries found only in the private part, which Zino can't take out. [named] is true if it was given
 * a title, rather than showing its `d` tag for want of one.
 */
data class UserList(
    val kind: Int,
    val d: String,
    val title: String,
    val people: List<String>,
    val hashtags: List<String>,
    val pubkey: String,
    val hidden: Set<String> = emptySet(),
    val description: String = "",
    val named: Boolean = false,
) {
    /** How Zino tells lists apart, the same way as an `a` tag does. */
    val key: String get() = "$kind:$d"

    /** The list's address, as an `a` tag names it: the same for every version of it. */
    val address: String get() = "$kind:$pubkey:$d"

    /** True if this is a list of hashtags rather than of people, even while it's empty. */
    val ofHashtags: Boolean
        get() = people.isEmpty() && (hashtags.isNotEmpty() || kind == Kind.INTERESTS || kind == Kind.INTEREST_SET)

    /** True if nothing is in it. */
    val isEmpty: Boolean get() = people.isEmpty() && hashtags.isEmpty()

    /**
     * True if this is a list to show. Some apps keep their own notes in these kinds, like when
     * notifications were last opened; those are empty and have no title. A set called "mute" is the
     * form mute lists had before kind 10000, and nobody wants it as a feed.
     */
    val shown: Boolean get() = !(kind == Kind.FOLLOW_SET && d == "mute") && (!isEmpty || named)
}

/**
 * Reads a list from its event and, if they could be opened, its private entries. The title is
 * the `title` tag, or the older `name` tag, or the `d` tag when it has neither.
 */
fun parseList(event: Event, private: Tags = emptyList()): UserList {
    val people = event.tags.values("p").filter(Hex::isKey).distinct()
    val hashtags = event.tags.values("t").map(::plainHashtag).filter { it.isNotEmpty() }.distinct()
    val hiddenPeople = private.values("p").filter(Hex::isKey).distinct() - people.toSet()
    val hiddenHashtags = private.values("t").map(::plainHashtag).filter { it.isNotEmpty() }.distinct() - hashtags.toSet()
    val d = event.tags.value("d").orEmpty()
    val title = event.tags.value("title")?.trim()?.takeIf { it.isNotEmpty() }
        ?: event.tags.value("name")?.trim()?.takeIf { it.isNotEmpty() }
    return UserList(
        event.kind,
        d,
        title ?: d,
        people + hiddenPeople,
        hashtags + hiddenHashtags,
        event.pubkey,
        (hiddenPeople + hiddenHashtags).toSet(),
        event.tags.value("description")?.trim().orEmpty(),
        named = title != null,
    )
}

/** A hashtag as lists hold it: lowercase, with no # or spaces. */
fun plainHashtag(text: String): String = text.filterNot { it.isWhitespace() }.removePrefix("#").lowercase()

/** True if every word of [query] is in the list's title or description, for searching lists. */
fun UserList.matches(query: String): Boolean {
    val text = "$title $description".lowercase()
    return query.lowercase().split(' ').filter { it.isNotBlank() }.all { it in text }
}

/**
 * Tags for a list after adding or removing one public entry, keeping every other tag (title,
 * description, entries) where it was. A hashtag is matched however another app wrote it, so
 * removing "nostr" also removes "#Nostr".
 */
fun withEntry(tags: Tags, name: String, value: String, add: Boolean): Tags {
    val rest = tags.filterNot { it.size >= 2 && it[0] == name && (it[1] == value || (name == "t" && plainHashtag(it[1]) == value)) }
    return if (add) rest + listOf(listOf(name, value)) else rest
}

/** Tags for a list after giving it a new title, in the old one's place; a list without one gets it after its `d` tag. */
fun withTitle(tags: Tags, title: String): Tags {
    val at = tags.indexOfFirst { it.firstOrNull() == "title" }
    val rest = tags.filterNot { it.firstOrNull() == "title" }
    val place = if (at >= 0) at else rest.indexOfFirst { it.firstOrNull() == "d" } + 1
    return rest.take(place) + listOf(listOf("title", title)) + rest.drop(place)
}
