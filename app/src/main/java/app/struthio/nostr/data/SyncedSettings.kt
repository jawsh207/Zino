/*
 * Which of an account's settings follow it to other devices, and how they're packed. Core keeps
 * them in a NIP-78 app data event (kind 30078), encrypted to yourself with NIP-44, so a relay sees
 * only that Zino stored something. Settings about this phone, like how often to check for
 * notifications, stay on the phone.
 */
package app.struthio.nostr.data

import android.content.SharedPreferences
import app.struthio.nostr.core.Hex
import app.struthio.nostr.core.Kind
import org.json.JSONArray
import org.json.JSONObject

/** The `d` tag naming Zino's settings among other apps' data (NIP-78). */
const val SETTINGS_D = "zino/settings"

/** The setting holding which of other people's lists you follow. No NIP has a list for this, so it's kept as app data. */
const val FOLLOWED_LISTS = "followed_lists"

/** Settings shared between devices, by their name in the account's preferences. */
private val SYNCED_FLAGS = listOf("link_previews", "video_embeds", "trust_filter", "thread_alerts")

/** The shared settings that are set on this phone, as JSON. Unset ones are left out, so defaults stay defaults. */
fun packSettings(prefs: SharedPreferences): String {
    val o = JSONObject()
    for (name in SYNCED_FLAGS) if (prefs.contains(name)) o.put(name, prefs.getBoolean(name, false))
    if (prefs.contains("zap_default")) o.put("zap_default", prefs.getLong("zap_default", 0L))
    prefs.getString("lookup_relays", null)?.let { relays ->
        o.put("lookup_relays", JSONArray(relays.split('\n').filter { it.isNotEmpty() }))
    }
    if (prefs.contains(FOLLOWED_LISTS)) o.put(FOLLOWED_LISTS, JSONArray(followedListAddresses(prefs)))
    return o.toString()
}

/** The addresses (`kind:pubkey:d`) of other people's lists this account follows. */
fun followedListAddresses(prefs: SharedPreferences): List<String> = runCatching {
    val array = JSONArray(prefs.getString(FOLLOWED_LISTS, null) ?: "[]")
    List(array.length()) { array.optString(it) }.filter(::isListAddress).distinct()
}.getOrDefault(emptyList())

/** True for the address of a kind of list that can be followed. */
private fun isListAddress(address: String): Boolean {
    val parts = address.split(':', limit = 3)
    return parts.size == 3 && parts[0].toIntOrNull() in Kind.SETS && Hex.isKey(parts[1])
}

/**
 * Takes up shared settings from another device. Anything of the wrong type is skipped, as another
 * version of Zino may have written it.
 */
fun unpackSettings(json: String, prefs: SharedPreferences) {
    val o = JSONObject(json)
    val edit = prefs.edit()
    for (name in SYNCED_FLAGS) (o.opt(name) as? Boolean)?.let { edit.putBoolean(name, it) }
    (o.opt("zap_default") as? Number)?.toLong()?.takeIf { it > 0 }?.let { edit.putLong("zap_default", it) }
    o.optJSONArray("lookup_relays")?.let { array ->
        val relays = List(array.length()) { array.optString(it) }.filter { it.startsWith("wss://") || it.startsWith("ws://") }
        if (relays.isNotEmpty()) edit.putString("lookup_relays", relays.joinToString("\n"))
    }
    o.optJSONArray(FOLLOWED_LISTS)?.let { edit.putString(FOLLOWED_LISTS, it.toString()) }
    edit.apply()
}
