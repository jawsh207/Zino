/*
 * Apps that can open events Zino doesn't draw (NIP-89). An app announces itself with a kind 31990
 * event naming the kinds it handles and a web address for each kind of link; people recommend an
 * app for a kind with a kind 31989 event pointing at it. Zino lists the apps the people you follow
 * recommend first. Only web addresses are used here; apps on the phone are offered through the
 * `nostr:` link itself, which Android hands to whichever installed app claims it.
 */
package app.struthio.nostr.core

import org.json.JSONObject

/** An app that can open some kinds: its name, picture, and web address templates by link type. */
class AppHandler(val address: String, val name: String, val picture: String?, val web: Map<String, String>) {
    /**
     * Where to open [code] (an nevent or naddr): the template for its type, or the one with no
     * type, with `<bech32>` replaced as NIP-89 describes.
     */
    fun linkFor(code: String): String? {
        val type = code.substringBefore('1')
        val template = web[type] ?: web[""] ?: return null
        return template.replace("<bech32>", code)
    }
}

/** Reads an app's announcement, or null if it has no web address to open things with. */
fun parseHandler(event: Event): AppHandler? {
    if (event.kind != Kind.HANDLER_INFO) return null
    val web = event.tags.filter { it.size >= 2 && it[0] == "web" && it[1].startsWith("https://") }
        .associate { it.getOrElse(2) { "" } to it[1] }
    if (web.isEmpty()) return null
    val meta = runCatching { JSONObject(event.content) }.getOrNull()
    val name = listOfNotNull(meta?.optString("display_name"), meta?.optString("name"), event.tags.value("d"))
        .firstOrNull { it.isNotBlank() } ?: return null
    return AppHandler(addressOf(event), name, meta?.optString("picture")?.takeIf { it.startsWith("https://") }, web)
}

/**
 * Orders apps for a kind: the most recommended (by [picks], kind 31989 events) first, then the rest
 * as found. Each pick's `a` tags name the apps it recommends.
 */
fun rankHandlers(handlers: List<AppHandler>, picks: List<Event>): List<AppHandler> {
    val votes = HashMap<String, Int>()
    picks.groupBy { it.pubkey }.values.map { it.maxBy { e -> e.createdAt } }.forEach { pick ->
        pick.tags.values("a").distinct().forEach { votes[it] = (votes[it] ?: 0) + 1 }
    }
    return handlers.distinctBy { it.address }.sortedByDescending { votes[it.address] ?: 0 }
}
