/*
 * Search: while you type, it suggests people, your lists, the hashtag and a search of posts; once
 * submitted, it shows matching posts, people and lists in tabs. A hashtag, Nostr address or nostr
 * link opens what it points at instead.
 */
package app.struthio.nostr.ui

import app.struthio.nostr.core.looksLikePrivateKey
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.struthio.nostr.R
import app.struthio.nostr.core.Entity
import app.struthio.nostr.core.Kind
import app.struthio.nostr.core.Nip19
import app.struthio.nostr.core.UserList
import app.struthio.nostr.core.isNip05Address
import app.struthio.nostr.core.matches
import app.struthio.nostr.core.plainHashtag
import app.struthio.nostr.data.Feed
import app.struthio.nostr.data.FeedSource
import app.struthio.nostr.str
import kotlinx.coroutines.launch

/** The kinds of result a search shows. */
private enum class SearchTab { POSTS, PEOPLE, LISTS }

/** Search for posts, people and lists. A hashtag, Nostr address or nostr link opens what it points at. */
@Composable
fun SearchScreen() {
    val core = LocalCore.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    // What results are showing for; blank while something new is being typed.
    var submitted by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(SearchTab.POSTS) }
    val people = rememberPeople(query)

    /** Opens what was typed if it's a hashtag, Nostr address or link; otherwise searches. */
    fun submit() {
        val text = query.trim()
        if (text.isEmpty()) return
        focus.clearFocus()
        when {
            // Never sent to a relay. Said here too, for a second try after the first notice is gone.
            looksLikePrivateKey(text) -> nav.say(str(R.string.that_is_a_private_key_not_searched))
            text.startsWith("#") && text.length > 1 -> nav.push(Screen.Hashtag(text.drop(1)))
            isNip05Address(text) && people.isNotEmpty() -> nav.push(Screen.Profile(people.first()))
            else -> when (val entity = Nip19.decode(text)) {
                is Entity.Profile -> nav.push(Screen.Profile(entity.pubkey))
                is Entity.Note -> nav.push(Screen.Thread(entity.id, entity.relays, entity.author))
                is Entity.Address -> scope.launch {
                    core.fetchAddress(entity.kind, entity.author, entity.identifier, entity.relays)?.let { nav.push(screenFor(it)) }
                        ?: nav.say(str(R.string.couldn_t_find_that_post))
                }
                else -> submitted = text
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        BackBar(str(R.string.search))
        OutlinedTextField(
            query,
            {
                query = it
                if (it.trim() != submitted) submitted = ""
            },
            placeholder = { Text(str(R.string.notes_people_tags_npub)) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = {
                Row {
                    ScanButton {
                        query = it.removePrefix("nostr:")
                        submit()
                    }
                    IconButton(onClick = ::submit) { Icon(Icons.Rounded.Search, str(R.string.search)) }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = PageGutter),
        )
        if (submitted.isBlank()) {
            Suggestions(query.trim(), people, Modifier.weight(1f), ::submit)
        } else {
            Results(submitted, people, tab, { tab = it }, Modifier.weight(1f))
        }
    }
}

/** What the text typed so far could mean: a search of posts, a hashtag, one of your lists, or people. */
@Composable
private fun Suggestions(text: String, people: List<String>, modifier: Modifier, onSearch: () -> Unit) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val mine by core.lists.collectAsState()
    val followed by core.followedLists.collectAsState()
    val tag = plainHashtag(text)
    // Only one word can be a hashtag, and a link or an address isn't one.
    val isTag = tag.isNotEmpty() && tag.length <= 40 && text.removePrefix("#").all { it.isLetterOrDigit() || it == '_' }
    val lists = if (text.length < 2) emptyList() else (mine + followed).filter { it.shown && it.kind != Kind.INTERESTS && it.matches(text) }.take(3)
    val searches = text.isNotEmpty() && !text.startsWith("#")
    val before = (if (searches) 1 else 0) + (if (isTag) 1 else 0)
    val count = before + lists.size + people.size
    LazyColumn(modifier, contentPadding = PaddingValues(horizontal = PageGutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (searches) item(key = "search") {
            CardRow(
                segmentShape(0, count),
                onSearch,
                headlineContent = { Text(str(R.string.search_posts_for_x, text), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingContent = { Icon(Icons.Rounded.Search, null) },
            )
        }
        if (isTag) item(key = "hashtag") {
            CardRow(
                segmentShape(before - 1, count),
                { nav.push(Screen.Hashtag(tag)) },
                headlineContent = { Text("#$tag", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingContent = { Icon(Icons.Rounded.Tag, null) },
            )
        }
        itemsIndexed(lists, key = { _, it -> it.address }) { index, list ->
            ListRow(list, segmentShape(before + index, count)) { nav.push(Screen.ListFeed(list)) }
        }
        itemsIndexed(people, key = { _, it -> it }) { index, pubkey ->
            PersonRow(core, pubkey, segmentShape(before + lists.size + index, count)) { nav.push(Screen.Profile(pubkey)) }
        }
    }
}

/** What a search found, in tabs. */
@Composable
private fun Results(text: String, people: List<String>, tab: SearchTab, onTab: (SearchTab) -> Unit, modifier: Modifier) {
    val core = LocalCore.current
    val nav = LocalNav.current
    val feed = remember(text) { Feed(core, FeedSource.Search(text)) }
    DisposableEffect(feed) {
        feed.start()
        onDispose { feed.stop() }
    }
    // Kept here rather than in its tab, so looking at another tab and back doesn't search again.
    val lists by produceState<List<UserList>?>(null, text) {
        value = null
        value = core.searchLists(text)
    }
    Column(modifier) {
        PrimaryTabRow(selectedTabIndex = tab.ordinal, containerColor = Color.Transparent) {
            SearchTab.entries.forEach { t ->
                Tab(
                    selected = tab == t,
                    onClick = { onTab(t) },
                    text = {
                        Text(
                            when (t) {
                                SearchTab.POSTS -> str(R.string.posts)
                                SearchTab.PEOPLE -> str(R.string.people)
                                SearchTab.LISTS -> str(R.string.lists)
                            },
                        )
                    },
                )
            }
        }
        when (tab) {
            SearchTab.POSTS -> NoteList(feed, Modifier.weight(1f).padding(top = 8.dp), empty = str(R.string.no_notes_found))
            SearchTab.PEOPLE -> if (people.isEmpty()) {
                Text(str(R.string.nobody_found), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = PageGutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    itemsIndexed(people, key = { _, it -> it }) { index, pubkey ->
                        PersonRow(core, pubkey, segmentShape(index, people.size)) { nav.push(Screen.Profile(pubkey)) }
                    }
                }
            }
            SearchTab.LISTS -> FoundLists(lists, Modifier.weight(1f)) { nav.push(Screen.ListFeed(it)) }
        }
    }
}
