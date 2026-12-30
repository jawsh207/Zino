/*
 * The text box for writing posts and messages, which suggests people to mention when you type @.
 */
package app.struthio.nostr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.struthio.nostr.core.Entity
import app.struthio.nostr.core.Nip19
import app.struthio.nostr.core.Hex

/** A link to a person in a saved draft, standing on its own (NIP-27). */
private val PERSON_LINK = Regex("""(?<![\p{L}\p{N}_])nostr:((?:npub|nprofile)1[02-9ac-hj-np-z]+)(?![\p{L}\p{N}_])""")

/**
 * Text being written, plus who each @name in it stands for. [initial] is text as a draft keeps it
 * ([stored]): its links to people become @names again, called what [nameOf] says.
 */
class NoteDraft(initial: String = "", nameOf: (String) -> String? = { null }) {
    val mentions: SnapshotStateMap<String, String> = mutableStateMapOf()
    var value by mutableStateOf(
        PERSON_LINK.replace(initial) { link ->
            val pubkey = (Nip19.decode(link.groupValues[1]) as? Entity.Profile)?.pubkey
            if (pubkey == null) link.value else "@" + mention(nameOf(pubkey).orEmpty(), pubkey)
        }.let { TextFieldValue(it, TextRange(it.length)) },
    )

    /** The text to publish: chosen @names become NIP-27 references. */
    fun finalText(relayHint: (String) -> List<String>): String =
        linked { "nostr:" + Nip19.nprofile(it, relayHint(it)) }.trim()

    /** The text to keep as a draft, with who each @name is in it, so that isn't lost with the screen. */
    fun stored(): String = linked { "nostr:" + Nip19.npub(it) }

    /** The text with [link] in place of each chosen @name, where it stands as a word of its own. */
    private fun linked(link: (String) -> String): String {
        if (mentions.isEmpty()) return value.text
        // Longest first, so @ann_lee isn't taken for @ann.
        val names = mentions.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        return Regex("""(?<![\p{L}\p{N}_])@($names)(?![\p{L}\p{N}_])""").replace(value.text) { found ->
            mentions[found.groupValues[1]]?.let(link) ?: found.value
        }
    }

    /** Notes who a name stands for, and gives it as it goes in the text: numbered if someone else here has it. */
    private fun mention(name: String, pubkey: String): String {
        val base = name.trim().replace(Regex("""\s+"""), "_").ifEmpty { Nip19.npub(pubkey).take(12) }
        val label = generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }
            .first { mentions[it] == null || mentions[it] == pubkey }
        mentions[label] = pubkey
        return label
    }

    /** Empties the text to send it, and returns what puts it back, before anything typed since. */
    fun take(): () -> Unit {
        val text = value.text
        val who = mentions.toMap()
        clear()
        return {
            val since = value.text
            who.forEach { (name, pubkey) -> mentions.putIfAbsent(name, pubkey) }
            value = (if (since.isBlank()) text else "$text\n$since").let { TextFieldValue(it, TextRange(it.length)) }
        }
    }

    /** Empties the text and its mentions. */
    fun clear() {
        value = TextFieldValue("")
        mentions.clear()
    }

    /** The word after an @ that the cursor sits in, if any. */
    val query: String?
        get() {
            val end = value.selection.end
            val start = value.text.lastIndexOf('@', (end - 1).coerceAtLeast(0))
            if (start < 0 || end <= start) return null
            if (start > 0 && !value.text[start - 1].isWhitespace()) return null
            val word = value.text.substring(start + 1, end)
            return word.takeIf { it.isNotEmpty() && it.length <= 30 && it.none(Char::isWhitespace) }
        }

    /** Puts the chosen person in place of the @word being typed, to be sent as a mention. */
    fun choose(name: String, pubkey: String) {
        val end = value.selection.end
        val start = value.text.lastIndexOf('@', end - 1)
        val label = mention(name, pubkey)
        val text = value.text.substring(0, start) + "@$label " + value.text.substring(end)
        value = TextFieldValue(text, TextRange(start + label.length + 2))
    }
}

/** A text field that offers people as soon as an @name is being typed, follows first. */
@Composable
fun NoteField(draft: NoteDraft, placeholder: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    val core = LocalCore.current
    val query = draft.query
    val people by liveQuery(emptyList<String>(), query) {
        if (query == null) {
            emptyList()
        } else {
            val follows = core.follows.value
            core.store.searchProfiles(query, 30).map { it.pubkey }.filter(Hex::isKey).sortedBy { it !in follows }.take(5)
        }
    }
    Column(modifier) {
        if (query != null && people.isNotEmpty()) {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 220.dp).padding(bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(people, key = { _, it -> it }) { index, pubkey ->
                    PersonRow(core, pubkey, segmentShape(index, people.size)) { draft.choose(core.displayName(pubkey), pubkey) }
                }
            }
        }
        OutlinedTextField(
            draft.value,
            { draft.value = it },
            placeholder = { Text(placeholder) },
            shape = RoundedCornerShape(24.dp),
            maxLines = maxLines,
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
        )
    }
}
