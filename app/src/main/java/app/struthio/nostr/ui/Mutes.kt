/*
 * Muted words, hashtags and threads (NIP-51 mute list). Posts, replies and notifications that
 * contain a muted word, carry a muted hashtag or belong to a muted thread are hidden everywhere in
 * the app. Threads are muted from a post's menu and listed here to open or unmute. The list is your
 * public mute list, so it follows you to other apps that read NIP-51; unmuting
 * also takes an entry out of its private part, where other apps often put them.
 */
package app.struthio.nostr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.struthio.nostr.R
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Nip19
import app.struthio.nostr.core.Part
import app.struthio.nostr.core.parseContent
import app.struthio.nostr.core.titleOf
import app.struthio.nostr.str

/** One muted entry: a word, or a hashtag when [hashtag] is true. */
private data class MutedTerm(val text: String, val hashtag: Boolean)

/** A post's title or its plain text on one line, to tell muted threads apart. */
private fun threadLine(event: Event): String =
    titleOf(event) ?: parseContent(event.content).filterIsInstance<Part.Text>()
        .joinToString(" ") { it.text }.replace(Regex("\\s+"), " ").trim()

/**
 * The muted words, hashtags and threads, with a field to add words and hashtags and a button to
 * remove each entry.
 */
@Composable
fun MutesScreen() {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val words by core.mutedWords.collectAsState()
    val tags by core.mutedTags.collectAsState()
    val mutedThreads by core.mutedThreads.collectAsState()
    val threads = remember(mutedThreads) { mutedThreads.toList() }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val terms = remember(words, tags) {
        tags.sorted().map { MutedTerm(it, true) } + words.sorted().map { MutedTerm(it, false) }
    }

    /** Adds or removes one entry, starting from the newest mute list on your relays. */
    fun change(term: MutedTerm, mute: Boolean) {
        if (busy) return
        busy = true
        scope.act(nav) {
            try {
                core.setMutedTerm(if (term.hashtag) "t" else "word", term.text, mute)
                if (mute) input = ""
            } finally {
                busy = false
            }
        }
    }

    /** Unmutes one thread, starting from the newest mute list on your relays. */
    fun unmute(thread: String) {
        if (busy) return
        busy = true
        scope.act(nav) {
            try {
                core.unmuteThreads(setOf(thread))
            } finally {
                busy = false
            }
        }
    }

    /** Adds what was typed: a hashtag if it starts with #, otherwise a word or phrase. */
    fun add() {
        val text = input.trim()
        if (text.isEmpty()) return
        change(MutedTerm(text.removePrefix("#"), text.startsWith("#")), mute = true)
    }

    Column(Modifier.fillMaxSize()) {
        BackBar(str(R.string.muted_words_hashtags_and_threads))
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                str(R.string.muted_words_explained),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    input,
                    { input = it },
                    Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text(str(R.string.add_a_word_or_hashtag)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                )
                Spacer(Modifier.width(8.dp))
                Button({ add() }, enabled = !busy && input.isNotBlank()) { Text(str(R.string.mute)) }
            }
            Spacer(Modifier.height(16.dp))
        }
        if (terms.isEmpty() && threads.isEmpty()) {
            Text(
                str(R.string.nothing_muted_yet),
                Modifier.fillMaxWidth().padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(
            Modifier.weight(1f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(terms, key = { _, term -> (if (term.hashtag) "#" else "w:") + term.text }) { index, term ->
                CardRow(
                    segmentShape(index, terms.size),
                    null,
                    headlineContent = { Text(if (term.hashtag) "#${term.text}" else term.text) },
                    leadingContent = { Icon(if (term.hashtag) Icons.Rounded.Tag else Icons.Rounded.TextFields, null) },
                    trailingContent = {
                        IconButton({ change(term, mute = false) }, enabled = !busy) {
                            Icon(Icons.Rounded.Close, str(R.string.unmute))
                        }
                    },
                )
            }
            if (threads.isNotEmpty()) {
                item(key = "threads") {
                    Text(
                        str(R.string.threads),
                        Modifier.padding(top = 16.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            itemsIndexed(threads, key = { _, id -> "e:$id" }) { index, id ->
                // The list holds only ids, so the post is looked up; one that's gone shows its id.
                val post by produceState<Event?>(null, id) {
                    value = core.fetchEvent(id)
                    value?.let { core.wantProfile(it.pubkey) }
                }
                CardRow(
                    segmentShape(index, threads.size),
                    { nav.push(Screen.Thread(id)) },
                    headlineContent = {
                        Text(
                            post?.let { core.displayName(it.pubkey) } ?: Nip19.note(id).let { it.take(12) + "…" + it.takeLast(4) },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = post?.let(::threadLine)?.takeIf { it.isNotEmpty() }?.let { line ->
                        { Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    },
                    leadingContent = { Icon(Icons.Rounded.Forum, null) },
                    trailingContent = {
                        IconButton({ unmute(id) }, enabled = !busy) {
                            Icon(Icons.Rounded.Close, str(R.string.unmute_thread))
                        }
                    },
                )
            }
        }
    }
}
