package app.struthio.nostr.data

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Settings that follow an account to other devices (NIP-78). */
@RunWith(RobolectricTestRunner::class)
class SyncedSettingsTest {
    // Two phones, as two settings files.
    private fun prefs(name: String) = RuntimeEnvironment.getApplication().getSharedPreferences(name, Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test
    fun sharedSettingsCarryOverAndPhoneSettingsStay() {
        val a = prefs("a")
        a.edit().putBoolean("video_embeds", true).putLong("zap_default", 2100).putString("lookup_relays", "wss://one.example\nwss://two.example")
            .putInt("notify_minutes", 30).commit()
        val b = prefs("b")
        unpackSettings(packSettings(a), b)
        assertTrue(b.getBoolean("video_embeds", false))
        assertEquals(2100L, b.getLong("zap_default", 0))
        assertEquals("wss://one.example\nwss://two.example", b.getString("lookup_relays", null))
        // How often to check is about the phone, and a setting never chosen stays at its default.
        assertFalse(b.contains("notify_minutes"))
        assertFalse(b.contains("link_previews"))
    }

    @Test
    fun followedListsCarryOverWithoutBadOnes() {
        val good = "39089:${"a".repeat(64)}:pack:one"
        val a = prefs("d")
        a.edit().putString(FOLLOWED_LISTS, """["$good","1:nope:x","$good"]""").commit()
        val b = prefs("e")
        unpackSettings(packSettings(a), b)
        assertEquals(listOf(good), followedListAddresses(b))
        // Unfollowing the last one carries over too.
        a.edit().putString(FOLLOWED_LISTS, "[]").commit()
        unpackSettings(packSettings(a), b)
        assertEquals(emptyList<String>(), followedListAddresses(b))
    }

    @Test
    fun badValuesAreSkipped() {
        val b = prefs("c")
        unpackSettings("""{"video_embeds":"yes","zap_default":-5,"lookup_relays":["https://not.a.relay"]}""", b)
        assertFalse(b.contains("video_embeds"))
        assertFalse(b.contains("zap_default"))
        assertFalse(b.contains("lookup_relays"))
    }
}
