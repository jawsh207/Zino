/*
 * Lists (NIP-51) as feeds: the screen with your follow sets, interest sets and followed hashtags,
 * and the lists by other people that you follow; the feed for one of them; the screen showing
 * what's in a list, where your own can be changed, renamed and deleted (NIP-09); the lists someone
 * has shared; and the sheet for putting someone in a follow set. Lists made in other apps show here
 * too. Entries another app made private are shown but can't be taken out here.
 */
package app.struthio.nostr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.struthio.nostr.R
import app.struthio.nostr.core.Event
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.UserList
import app.struthio.nostr.core.parseList
import app.struthio.nostr.core.plainHashtag
import app.struthio.nostr.data.Feed
import app.struthio.nostr.data.FeedSource
import app.struthio.nostr.plural
import app.struthio.nostr.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The feed a list stands for: its people's posts, or posts with its hashtags. */
fun UserList.feedSource(): FeedSource = if (ofHashtags) FeedSource.Topics(hashtags) else FeedSource.People(people)

/** What a list is called on screen; the followed hashtags have no title of their own. */
internal fun UserList.label(): String = if (kind == Kind.INTERESTS) str(R.string.hashtags_you_follow) else title

/** What's in a list, in a few words: how many people, or which hashtags. */
private fun UserList.contents(): String = when {
    isEmpty -> str(R.string.nothing_in_it_yet)
    ofHashtags -> hashtags.joinToString(" ") { "#$it" }
    else -> plural(R.plurals.x_people, people.size, people.size)
}

/** The screen an event opens in: a list's feed for a list, otherwise its thread. */
fun screenFor(event: Event): Screen =
    if (event.kind in Kind.SETS) Screen.ListFeed(parseList(event)) else Screen.Thread(event.id)

/** The newest version of a list while it's yours or followed; otherwise as it was when opened. */
@Composable
private fun latestOf(list: UserList): UserList {
    val core = LocalCore.current
    val mine by core.lists.collectAsState()
    val followed by core.followedLists.collectAsState()
    return (mine + followed).firstOrNull { it.address == list.address } ?: list
}

/** A list as a row: its title, what's in it, and who made it when that isn't you. */
@Composable
fun ListRow(list: UserList, shape: Shape, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val core = LocalCore.current
    val someoneElses = list.pubkey != core.me
    if (someoneElses) LaunchedEffect(list.pubkey) { core.wantProfile(list.pubkey) }
    CardRow(
        shape,
        onClick,
        headlineContent = { Text(list.label(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(
                if (someoneElses) str(R.string.by_x_and_what, core.displayName(list.pubkey), list.contents()) else list.contents(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingContent = { Icon(if (list.ofHashtags) Icons.Rounded.Tag else Icons.Rounded.Group, null) },
        trailingContent = trailing,
    )
}

/** A list quoted in a post: its title, description and what's in it. */
@Composable
fun ListSummary(list: UserList) {
    Column(Modifier.padding(top = 4.dp)) {
        Text(list.label(), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (list.description.isNotEmpty()) {
            Text(list.description, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Text(list.contents(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What the + on the lists screen can start. */
private enum class NewList { PEOPLE, HASHTAGS, FOLLOW_HASHTAG }

/** Your lists and the ones you follow, each opening its feed, and a + to start more. */
@Composable
fun ListsScreen() {
    val core = LocalCore.current
    val nav = LocalNav.current
    val all by core.lists.collectAsState()
    val lists = all.filter { it.shown }
    val followed by core.followedLists.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<NewList?>(null) }
    Column(Modifier.fillMaxSize()) {
        BackBar(str(R.string.lists)) {
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.Add, str(R.string.add)) }
                DropdownMenu(menu, { menu = false }) {
                    NewList.entries.forEach { choice ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when (choice) {
                                        NewList.PEOPLE -> str(R.string.new_list_of_people)
                                        NewList.HASHTAGS -> str(R.string.new_list_of_hashtags)
                                        NewList.FOLLOW_HASHTAG -> str(R.string.follow_a_hashtag)
                                    },
                                )
                            },
                            onClick = {
                                menu = false
                                adding = choice
                            },
                        )
                    }
                }
            }
        }
        if (lists.isEmpty() && followed.isEmpty()) {
            Text(
                str(R.string.your_lists_show_here),
                modifier = Modifier.padding(horizontal = PageGutter),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = PageGutter, end = PageGutter, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // Headings only once there are two groups to tell apart.
            if (lists.isNotEmpty() && followed.isNotEmpty()) item(key = "yours") { GroupTitle(str(R.string.your_lists)) }
            itemsIndexed(lists, key = { _, it -> it.address }) { index, list ->
                ListRow(
                    list,
                    segmentShape(index, lists.size),
                    trailing = {
                        IconButton({ nav.push(Screen.ListMembers(list)) }) { Icon(Icons.Rounded.Edit, str(R.string.edit_list)) }
                    },
                ) { nav.push(if (list.isEmpty) Screen.ListMembers(list) else Screen.ListFeed(list)) }
            }
            if (followed.isNotEmpty()) item(key = "followed") { GroupTitle(str(R.string.lists_you_follow)) }
            itemsIndexed(followed, key = { _, it -> "followed " + it.address }) { index, list ->
                ListRow(list, segmentShape(index, followed.size)) { nav.push(Screen.ListFeed(list)) }
            }
        }
    }
    adding?.let { NewListDialog(it) { adding = null } }
}

/** A heading over a group of rows. */
@Composable
private fun GroupTitle(text: String) {
    Text(
        text,
        Modifier.padding(top = 16.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Asks for a new list's name and opens it to be filled, or for a hashtag to follow. */
@Composable
private fun NewListDialog(what: NewList, onClose: () -> Unit) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val hashtag = what == NewList.FOLLOW_HASHTAG
    TextDialog(
        title = when (what) {
            NewList.PEOPLE -> str(R.string.new_list_of_people)
            NewList.HASHTAGS -> str(R.string.new_list_of_hashtags)
            NewList.FOLLOW_HASHTAG -> str(R.string.follow_a_hashtag)
        },
        label = str(if (hashtag) R.string.hashtag else R.string.list_name),
        confirm = str(if (hashtag) R.string.follow_hashtag else R.string.create),
        onClose = onClose,
    ) { text ->
        // In the app's own scope, as this dialog closes before the work is done.
        core.scope.act(nav) {
            if (hashtag) {
                core.setFollowedHashtag(text, true)
            } else {
                val list = core.createList(if (what == NewList.PEOPLE) Kind.FOLLOW_SET else Kind.INTEREST_SET, text)
                withContext(Dispatchers.Main) { nav.push(Screen.ListMembers(list)) }
            }
        }
    }
}

/** A dialog asking for one line of text. */
@Composable
private fun TextDialog(title: String, label: String, confirm: String, initial: String = "", onClose: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it.take(60) }, label = { Text(label) }, singleLine = true) },
        confirmButton = {
            TextButton(
                {
                    onClose()
                    onDone(text.trim())
                },
                enabled = text.any { !it.isWhitespace() && it != '#' },
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClose) { Text(str(R.string.cancel)) } },
    )
}

/** Follows someone else's list, or stops. */
@Composable
private fun FollowListButton(list: UserList) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val followed by core.followedLists.collectAsState()
    val following = followed.any { it.address == list.address }
    TextButton({ core.scope.act(nav) { core.setFollowingList(list, !following) } }) {
        Text(if (following) str(R.string.unfollow_hashtag) else str(R.string.follow))
    }
}

/** One list's feed, following changes to the list while it's open. */
@Composable
fun ListFeedScreen(opened: UserList) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val list = latestOf(opened)
    val source = list.feedSource()
    // With nothing in the list there's nothing to ask relays for.
    val feed = remember(source) { if (list.isEmpty) null else Feed(core, source) }
    DisposableEffect(feed) {
        feed?.start()
        onDispose { feed?.stop() }
    }
    Column(Modifier.fillMaxSize()) {
        BackBar(list.label()) {
            val mine = list.pubkey == core.me
            if (!mine) FollowListButton(list)
            IconButton({ nav.push(Screen.ListMembers(list)) }) {
                if (mine) Icon(Icons.Rounded.Edit, str(R.string.edit_list))
                else Icon(if (list.ofHashtags) Icons.Rounded.Tag else Icons.Rounded.Group, str(R.string.whats_in_this_list))
            }
        }
        if (feed != null) {
            NoteList(feed, Modifier.weight(1f))
        } else {
            Text(str(R.string.nothing_in_it_yet), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What's in a list. Your own can be added to, taken from, renamed and deleted; others can be followed. */
@Composable
fun ListMembersScreen(opened: UserList) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val list = latestOf(opened)
    val mine = list.pubkey == core.me
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    /** Adds an entry or takes it out. One at a time: each change starts from the last one's result. */
    fun change(value: String, add: Boolean) {
        if (busy) return
        busy = true
        scope.act(nav) {
            try {
                core.setEntry(list, value, add)
            } finally {
                busy = false
            }
        }
    }

    /** Adds the typed hashtag. */
    fun addHashtag() {
        val tag = plainHashtag(input)
        if (tag.isEmpty() || busy) return
        input = ""
        change(tag, true)
    }

    /** The end of a row: a button to take the entry out, or a lock on one Zino can't change. */
    @Composable
    fun Remove(value: String) {
        if (value in list.hidden) {
            Icon(Icons.Rounded.Lock, str(R.string.private_entry))
        } else {
            IconButton({ change(value, false) }, enabled = !busy) { Icon(Icons.Rounded.Close, str(R.string.remove)) }
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        BackBar(list.label()) {
            if (!mine) FollowListButton(list)
            // The followed hashtags are one list that always exists; sets can be renamed and go.
            if (mine && list.kind != Kind.INTERESTS) {
                IconButton({ renaming = true }) { Icon(Icons.Rounded.Edit, str(R.string.rename_list)) }
                IconButton({ deleting = true }) { Icon(Icons.Rounded.Delete, str(R.string.delete_list)) }
            }
        }
        if (list.description.isNotEmpty()) {
            Text(
                list.description,
                Modifier.padding(horizontal = PageGutter).padding(bottom = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (mine) {
            OutlinedTextField(
                input,
                { input = it },
                placeholder = { Text(str(if (list.ofHashtags) R.string.hashtag else R.string.add_people_by_name_or_npub)) },
                trailingIcon = if (list.ofHashtags) {
                    { IconButton(::addHashtag, enabled = !busy && input.isNotBlank()) { Icon(Icons.Rounded.Add, str(R.string.add)) } }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = if (list.ofHashtags) KeyboardActions(onDone = { addHashtag() }) else KeyboardActions.Default,
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = PageGutter),
            )
        }
        // While a name is being typed, the people it could be stand in for the list.
        val found = if (mine && !list.ofHashtags && input.isNotBlank()) rememberPeople(input) else null
        if (found == null && list.isEmpty) {
            Text(str(R.string.nothing_in_it_yet), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = PageGutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            when {
                found != null -> itemsIndexed(found, key = { _, it -> "found $it" }) { index, pubkey ->
                    val inIt = pubkey in list.people
                    PersonRow(
                        core,
                        pubkey,
                        segmentShape(index, found.size),
                        trailing = {
                            if (inIt) Icon(Icons.Rounded.Check, str(R.string.already_in_this_list)) else Icon(Icons.Rounded.Add, str(R.string.add))
                        },
                    ) {
                        if (!inIt && !busy) {
                            input = ""
                            change(pubkey, true)
                        }
                    }
                }
                list.ofHashtags -> itemsIndexed(list.hashtags, key = { _, it -> "#$it" }) { index, tag ->
                    CardRow(
                        segmentShape(index, list.hashtags.size),
                        { nav.push(Screen.Hashtag(tag)) },
                        headlineContent = { Text("#$tag") },
                        leadingContent = { Icon(Icons.Rounded.Tag, null) },
                        trailingContent = if (mine) ({ Remove(tag) }) else null,
                    )
                }
                else -> itemsIndexed(list.people, key = { _, it -> it }) { index, pubkey ->
                    PersonRow(
                        core,
                        pubkey,
                        segmentShape(index, list.people.size),
                        trailing = if (mine) ({ Remove(pubkey) }) else null,
                    ) { nav.push(Screen.Profile(pubkey)) }
                }
            }
        }
    }
    if (renaming) {
        TextDialog(str(R.string.rename_list), str(R.string.list_name), str(R.string.save), list.title, { renaming = false }) { title ->
            scope.act(nav) { core.renameList(list, title) }
        }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(str(R.string.delete_x, list.title)) },
            text = { Text(str(R.string.relays_are_asked_to_remove_it)) },
            confirmButton = {
                TextButton({
                    deleting = false
                    // In the app's own scope: the screen closes once the list is gone.
                    core.scope.act(nav) {
                        core.deleteList(list)
                        withContext(Dispatchers.Main) {
                            nav.stack.removeAll { it is Screen.ListMembers && it.list.address == list.address || it is Screen.ListFeed && it.list.address == list.address }
                        }
                    }
                }) { Text(str(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ deleting = false }) { Text(str(R.string.cancel)) } },
        )
    }
}

/** The lists someone has shared, to look at or follow. */
@Composable
fun ListsByScreen(pubkey: String) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val lists by produceState<List<UserList>?>(null, pubkey) { value = core.listsBy(pubkey) }
    Column(Modifier.fillMaxSize()) {
        BackBar(str(R.string.lists_by_x, core.displayName(pubkey)))
        FoundLists(lists, Modifier.weight(1f)) { nav.push(Screen.ListFeed(it)) }
    }
}

/** Lists looked up on relays: a spinner while they're null, then the lists or a word that there are none. */
@Composable
fun FoundLists(lists: List<UserList>?, modifier: Modifier = Modifier, onOpen: (UserList) -> Unit) {
    when {
        lists == null -> Loading(Modifier.fillMaxWidth().padding(48.dp))
        lists.isEmpty() -> Text(str(R.string.no_lists_found), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> LazyColumn(modifier, contentPadding = PaddingValues(horizontal = PageGutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(lists, key = { _, it -> it.address }) { index, list ->
                ListRow(list, segmentShape(index, lists.size)) { onOpen(list) }
            }
        }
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
