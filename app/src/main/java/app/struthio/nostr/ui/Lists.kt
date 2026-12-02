/*
 * Your lists (NIP-51) as feeds: the screen listing your follow sets, interest sets and followed
 * hashtags, where a set can also be deleted (NIP-09), the feed for one of them, and the sheet for
 * putting someone in a follow set. Lists made
 * in other apps show here too.
 */
package app.struthio.nostr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.struthio.nostr.R
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.UserList
import app.struthio.nostr.data.Feed
import app.struthio.nostr.data.FeedSource
import app.struthio.nostr.plural
import app.struthio.nostr.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The feed a list stands for: its people's posts, or posts with its hashtags. */
fun UserList.feedSource(): FeedSource = if (people.isNotEmpty()) FeedSource.People(people) else FeedSource.Topics(hashtags)

/** Your lists, each opening its feed. */
@Composable
fun ListsScreen() {
    val core = LocalCore.current
    val nav = LocalNav.current
    val lists by core.lists.collectAsState()
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf<UserList?>(null) }
    Column(Modifier.fillMaxSize()) {
        BackBar(str(R.string.lists))
        if (lists.isEmpty()) {
            Text(
                str(R.string.your_lists_show_here),
                modifier = Modifier.padding(horizontal = PageGutter),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = PageGutter, end = PageGutter, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(lists, key = { _, it -> it.key }) { index, list ->
                val title = if (list.kind == Kind.INTERESTS) str(R.string.hashtags_you_follow) else list.title
                CardRow(
                    segmentShape(index, lists.size),
                    { nav.push(Screen.ListFeed(title, list.feedSource())) },
                    headlineContent = { Text(title) },
                    supportingContent = {
                        Text(
                            if (list.people.isNotEmpty()) plural(R.plurals.x_people, list.people.size, list.people.size)
                            else list.hashtags.joinToString(" ") { "#$it" },
                            maxLines = 1,
                        )
                    },
                    leadingContent = { Icon(if (list.people.isNotEmpty()) Icons.Rounded.Group else Icons.Rounded.Tag, null) },
                    // The followed hashtags are one list that always exists; sets can go.
                    trailingContent = if (list.kind == Kind.INTERESTS) null else {
                        { IconButton({ deleting = list }) { Icon(Icons.Rounded.Delete, str(R.string.delete_list)) } }
                    },
                )
            }
        }
    }
    deleting?.let { list ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(str(R.string.delete_x, list.title)) },
            text = { Text(str(R.string.relays_are_asked_to_remove_it)) },
            confirmButton = {
                TextButton({
                    deleting = null
                    scope.act(nav) { core.deleteList(list) }
                }) { Text(str(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ deleting = null }) { Text(str(R.string.cancel)) } },
        )
    }
}

/** One list's feed. */
@Composable
fun ListFeedScreen(title: String, source: FeedSource) {
    val core = LocalCore.current
    val feed = remember(source) { Feed(core, source) }
    DisposableEffect(feed) {
        feed.start()
        onDispose { feed.stop() }
    }
    Column(Modifier.fillMaxSize()) {
        BackBar(title)
        NoteList(feed, Modifier.weight(1f))
    }
}

/** Puts someone in your follow sets or takes them out, or starts a new set with them in it. */
@Composable
fun AddToListSheet(pubkey: String, onDismiss: () -> Unit) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    // Bumped after each change, to read the sets again.
    var version by remember { mutableIntStateOf(0) }
    val sets by produceState(emptyList<UserList>(), version) { value = withContext(Dispatchers.IO) { core.followSets() } }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    /** Runs a change to a set, then shows the sets as they now are. */
    fun change(block: suspend () -> Unit) {
        busy = true
        scope.act(nav) {
            try {
                block()
            } finally {
                busy = false
                version++
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(str(R.string.add_to_list), style = MaterialTheme.typography.titleMedium)
            sets.forEach { set ->
                val inIt = pubkey in set.people
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(inIt, { change { core.setInList(set.d, set.title, pubkey, !inIt) } }, enabled = !busy)
                    Text(set.title, modifier = Modifier.weight(1f))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, label = { Text(str(R.string.new_list)) }, singleLine = true, modifier = Modifier.weight(1f))
                Button(
                    {
                        val title = name.trim()
                        name = ""
                        change { core.setInList(null, title, pubkey, true) }
                    },
                    enabled = name.isNotBlank() && !busy,
                ) { Text(str(R.string.create)) }
            }
        }
    }
}
