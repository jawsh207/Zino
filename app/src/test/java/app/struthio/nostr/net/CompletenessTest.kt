package app.struthio.nostr.net

import app.struthio.nostr.core.Draft
import app.struthio.nostr.core.Filter
import app.struthio.nostr.core.Keys
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.LocalSigner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** NIP-67: relays saying whether they sent everything, and fetching the rest when they didn't. */
class CompletenessTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pool = RelayPool(scope) { null }.apply { activityStarted() }
    private val signer = LocalSigner(Keys.generate())
    private val filter = Filter(kinds = listOf(Kind.NOTE))
    private val posts = (1L..5L).map { signer.signNow(Draft(signer.pubkey, it * 100, Kind.NOTE, emptyList(), "post $it")) }

    @After
    fun tearDown() = scope.cancel()

    /** A relay that sends at most two posts at a time, with hints if [hints] is set. */
    private fun capped(hints: Boolean) = FakeRelay { message, send, _ ->
        val until = message.getJSONObject(2).optLong("until", Long.MAX_VALUE)
        val matching = posts.filter { it.createdAt <= until }.sortedByDescending { it.createdAt }
        matching.take(2).forEach { send("[\"EVENT\",\"${message.getString(1)}\",${it.toJson()}]") }
        val hint = if (!hints) "" else if (matching.size > 2) ",[\"more\"]" else ",[\"finish\"]"
        send("[\"EOSE\",\"${message.getString(1)}\"$hint]")
    }

    @Test
    fun hintsAreReadAndUnknownOnesIgnored() {
        assertEquals(Completeness.FINISHED, completeness(JSONArray("""["EOSE","s1",["finish"]]""")))
        assertEquals(Completeness.MORE, completeness(JSONArray("""["EOSE","s1",["new","more"]]""")))
        assertNull(completeness(JSONArray("""["EOSE","s1"]""")))
        assertNull(completeness(JSONArray("""["EOSE","s1",[]]""")))
        assertNull(completeness(JSONArray("""["EOSE","s1",["new"]]""")))
        assertNull(completeness(JSONArray("""["EOSE","s1","finish"]""")))
    }

    @Test
    fun aPageSaysWhetherThereIsMore() = runBlocking {
        val relay = capped(hints = true)
        val page = pool.page(relay.url, filter) { _, _ -> }
        assertTrue(page.answered)
        assertEquals(Completeness.MORE, page.hint)
        relay.close()
    }

    @Test
    fun olderPostsAreFetchedUntilTheRelaySaysThatIsAll() = runBlocking {
        val relay = capped(hints = true)
        val found = ConcurrentHashMap.newKeySet<String>()
        assertTrue(pool.older(relay.url, filter, 500) { event, _ -> found += event.id })
        assertEquals(posts.map { it.id }.toSet(), found.toSet())
        // 500 and 400, 400 and 300, 300 and 200, then 200 and 100, which finishes.
        assertEquals(4, relay.requests.get())
        relay.close()
    }

    @Test
    fun aRelayWithoutHintsIsAskedUntilNothingOlderComes() = runBlocking {
        val relay = capped(hints = false)
        val found = ConcurrentHashMap.newKeySet<String>()
        assertTrue(pool.older(relay.url, filter, 500) { event, _ -> found += event.id })
        assertEquals(posts.map { it.id }.toSet(), found.toSet())
        assertEquals(5, relay.requests.get())
        relay.close()
    }

    @Test
    fun stoppingPartwayIsNotTheEnd() = runBlocking {
        val relay = FakeRelay { message, send, _ -> send("""["CLOSED","${message.getString(1)}","error: busy"]""") }
        assertFalse(pool.older(relay.url, filter, 500) { _, _ -> })
        relay.close()
    }

    @Test
    fun aRelayThatRefusesIsNotAnAnswer() = runBlocking {
        val relay = FakeRelay { message, send, _ -> send("""["CLOSED","${message.getString(1)}","blocked: no"]""") }
        assertFalse(pool.page(relay.url, filter) { _, _ -> }.answered)
        relay.close()
    }
}
