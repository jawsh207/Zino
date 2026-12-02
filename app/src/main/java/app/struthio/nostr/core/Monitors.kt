/*
 * What relay monitors say about a relay (NIP-66). Monitors check relays from their own servers and
 * publish a kind 30166 event per relay each time it answers, named by the relay's address in its
 * `d` tag. Zino reads them to add an outside view to the one from its own connections. A monitor
 * that stopped reporting a relay says nothing about it being down, only that it wasn't seen lately.
 */
package app.struthio.nostr.core

/** NIP-66 relay discovery: one monitor's latest report on one relay. */
const val RELAY_REPORT = 30166

/**
 * What the monitors agree on: how many saw the relay lately, the newest report, the typical time
 * to connect, and what they found it needs (payment, sign-in) and supports.
 */
class MonitorSummary(
    val monitors: Int,
    val newest: Long,
    val openMs: Int?,
    val payment: Boolean?,
    val auth: Boolean?,
    val nips: List<Int>,
    val network: String?,
)

/** The ways a relay's address may be written in a monitor's `d` tag. */
fun reportIds(url: String): List<String> {
    val bare = url.trimEnd('/')
    return listOf(bare, "$bare/")
}

/**
 * Sums up reports on one relay, one per monitor (its newest), from [reports] made after [since].
 * Times are the middle value, so one far-away monitor doesn't skew them; a requirement counts when
 * most monitors that mention it agree.
 */
fun summarizeReports(reports: List<Event>, since: Long): MonitorSummary? {
    val latest = reports.filter { it.kind == RELAY_REPORT && it.createdAt >= since }
        .groupBy { it.pubkey }.values.map { list -> list.maxBy { it.createdAt } }
    if (latest.isEmpty()) return null
    val open = latest.mapNotNull { it.tags.value("rtt-open")?.toIntOrNull()?.takeIf { ms -> ms > 0 } }.sorted()
    /** True, false or unknown for an `R` requirement, by majority of the monitors that state it. */
    fun requirement(name: String): Boolean? {
        val said = latest.mapNotNull { e ->
            val values = e.tags.values("R")
            when {
                name in values -> true
                "!$name" in values -> false
                else -> null
            }
        }
        if (said.isEmpty()) return null
        return said.count { it } * 2 > said.size
    }
    return MonitorSummary(
        monitors = latest.size,
        newest = latest.maxOf { it.createdAt },
        openMs = open.getOrNull(open.size / 2),
        payment = requirement("payment"),
        auth = requirement("auth"),
        nips = latest.flatMap { e -> e.tags.values("N").mapNotNull { it.toIntOrNull() } }.distinct().sorted(),
        network = latest.firstNotNullOfOrNull { it.tags.value("n") },
    )
}
