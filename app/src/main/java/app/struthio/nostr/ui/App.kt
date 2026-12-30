/*
 * The app's frame and navigation: the four tabs (Home, Messages, Wallet, Notifications), a stack
 * of screens on top of them, the back gesture, snackbar messages, and opening nostr: links and
 * the "zino:" links that launcher shortcuts and widgets send, and text shared from other apps (see
 * Shortcuts.kt).
 */
package app.struthio.nostr.ui

import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import app.struthio.nostr.str
import app.struthio.nostr.R
import app.struthio.nostr.Shortcuts
import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarDefaults
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import app.struthio.nostr.core.Entity
import app.struthio.nostr.core.Nip19
import app.struthio.nostr.data.Core
import app.struthio.nostr.core.UserList
import app.struthio.nostr.core.SharedPassage
import app.struthio.nostr.core.parseShared
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Every screen that can be opened on top of the tabs. */
sealed interface Screen {
    /** A post and its replies. */
    data class Thread(val id: String, val relays: List<String> = emptyList(), val author: String? = null) : Screen
    /** A person's profile. */
    data class Profile(val pubkey: String) : Screen
    /** Who a person follows, or who follows them. */
    data class People(val pubkey: String, val followers: Boolean) : Screen
    /** Posts with a hashtag. */
    data class Hashtag(val tag: String) : Screen
    /** Writing a post, maybe quoting another. */
    data class Compose(val quote: String? = null) : Screen
    /** A private conversation. */
    data class Chat(val room: String) : Screen
    /** Starting a new private conversation. */
    data object NewMessage : Screen
    /** Details about one relay. */
    data class RelayInfo(val url: String) : Screen
    /** Searching people, posts and lists. */
    data object Search : Screen
    /** Settings. */
    data object Settings : Screen
    /** Your relay lists. */
    data object Relays : Screen
    /** Checking that your profile and relay lists reach your relays. */
    data object AccountCheck : Screen
    /** Editing your profile. */
    data object EditProfile : Screen
    /** Your bookmarks. */
    data object Bookmarks : Screen

    /** Muted words and hashtags. */
    data object Mutes : Screen

    /** Your lists of people and hashtags (NIP-51). */
    data object Lists : Screen

    /** One list's feed. The list is as it was when opened; the screen follows its changes. */
    data class ListFeed(val list: UserList) : Screen

    /** Who or what is in a list, and changing it when it's yours. */
    data class ListMembers(val list: UserList) : Screen

    /** The lists someone has shared. */
    data class ListsBy(val pubkey: String) : Screen
}

/** Whether the screen this sits in is the one being looked at. Hidden screens stop playing media. */
val LocalScreenActive = compositionLocalOf { true }

/** The same place, whichever way it was reached: relay and author hints don't make a thread a new one. */
private fun Screen.sameAs(other: Screen): Boolean = when {
    this is Screen.Thread && other is Screen.Thread -> id == other.id
    // A list may have changed since it was opened; its address hasn't.
    this is Screen.ListFeed && other is Screen.ListFeed -> list.address == other.list.address
    this is Screen.ListMembers && other is Screen.ListMembers -> list.address == other.list.address
    else -> this == other
}

/** The screen stack: open screens, go back, and show short messages. */
class Nav(private val scope: CoroutineScope, private val snackbar: SnackbarHostState) {
    val stack = mutableStateListOf<Screen>()

    /**
     * Opens [screen]. If it's already open further back, Zino goes back to it instead of stacking
     * another copy: going round in circles (a profile, its followers, the same profile; a chat, its
     * person, the same chat) would otherwise leave a back gesture for every lap.
     */
    fun push(screen: Screen) {
        val open = stack.indexOfFirst { it.sameAs(screen) }
        if (open < 0) {
            stack += screen
            return
        }
        while (stack.lastIndex > open) stack.removeAt(stack.lastIndex)
    }

    /** Tapping Home while already there. */
    val homeTapped = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Closes the top screen. */
    fun pop() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
    }

    /** Shows a short message at the bottom of the screen, replacing any already showing. */
    fun say(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }
}

/** A tab in the bottom bar, with its icons when chosen and not. */
private class Tab(val label: String, val on: ImageVector, val off: ImageVector)

private val TABS get() = listOf(
    Tab(str(R.string.home), Icons.Rounded.Home, Icons.Outlined.Home),
    Tab(str(R.string.messages), Icons.Rounded.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    Tab(str(R.string.wallet), Icons.Rounded.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet),
    Tab(str(R.string.notifications), Icons.Rounded.Notifications, Icons.Outlined.NotificationsNone),
)

/**
 * The whole app: sign-in when signed out, otherwise the tabs, the screen stack and the bottom bar.
 */
@Composable
fun App(core: Core, deepLink: MutableStateFlow<String?>) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val nav = remember { Nav(scope, snackbar) }
    val signer by core.signer.collectAsState()
    val pager = rememberPagerState { TABS.size }
    var pendingWallet by remember { mutableStateOf<String?>(null) }
    val link by deepLink.collectAsState()
    var scanning by remember { mutableStateOf(false) }
    var shared by remember { mutableStateOf<SharedPassage?>(null) }

    LaunchedEffect(link, signer) {
        val target = link ?: return@LaunchedEffect
        if (signer == null) return@LaunchedEffect
        deepLink.value = null
        when (target) {
            Shortcuts.LINK_COMPOSE -> nav.push(Screen.Compose())
            Shortcuts.LINK_MESSAGES -> {
                nav.stack.clear()
                pager.requestScrollToPage(1)
            }
            Shortcuts.LINK_WALLET -> {
                nav.stack.clear()
                pager.requestScrollToPage(2)
            }
            Shortcuts.LINK_SCAN -> scanning = true
        }
        Shortcuts.sharedText(target)?.let { shared = parseShared(it) }
        if (target.startsWith("zino:")) return@LaunchedEffect
        if (target.startsWith("nostr+walletconnect:")) {
            pendingWallet = target
            nav.stack.clear()
            pager.requestScrollToPage(2)
        } else {
            when (val entity = Nip19.decode(target)) {
                is Entity.Profile -> nav.push(Screen.Profile(entity.pubkey))
                is Entity.Note -> nav.push(Screen.Thread(entity.id, entity.relays, entity.author))
                // Looked up outside this effect: clearing the link above restarts it, which would cancel the lookup.
                is Entity.Address -> scope.launch {
                    core.fetchAddress(entity.kind, entity.author, entity.identifier, entity.relays)?.let { nav.push(screenFor(it)) }
                        ?: nav.say(str(R.string.couldn_t_find_that_post))
                }
                else -> Unit
            }
        }
    }

    // News from behind the screens, like posts kept until there's a connection, or sent at last.
    LaunchedEffect(core) { core.notices.collect { nav.say(it) } }
    // This can happen in the background, so it's kept until Zino is on screen to say it.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(core, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            core.gaveUp.collect { news ->
                if (news != null) {
                    nav.say(news)
                    core.gaveUpSeen()
                }
            }
        }
    }

    CompositionLocalProvider(LocalCore provides core, LocalNav provides nav) {
        if (signer == null) {
            Scaffold(contentWindowInsets = WindowInsets(0), snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                Onboarding(Modifier.padding(padding))
            }
            return@CompositionLocalProvider
        }
        BackHandler(nav.stack.isNotEmpty()) { nav.pop() }
        // Back from another tab goes home. From home it falls through and leaves the app.
        BackHandler(nav.stack.isEmpty() && pager.targetPage != 0) { scope.launch { pager.animateScrollToPage(0) } }
        val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        LaunchedEffect(Unit) {
            if (!core.prefs.getBoolean("asked_notifications", false)) {
                core.prefs.edit().putBoolean("asked_notifications", true).apply()
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val top = nav.stack.lastOrNull()
        val me = signer!!.pubkey
        val unreadAlerts by liveQuery(0, me) { core.unreadAlerts(me).size }
        val muted by core.muted.collectAsState()
        val unreadDms by liveQuery(0, me, muted) { core.unreadRooms(me).values.sum() }

        Scaffold(
            contentWindowInsets = WindowInsets(0),
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (top == null) {
                    ShortNavigationBar(windowInsets = ShortNavigationBarDefaults.windowInsets.union(WindowInsets.ime)) {
                        TABS.forEachIndexed { index, item ->
                            val badge = when (index) {
                                1 -> unreadDms
                                3 -> unreadAlerts
                                else -> 0
                            }
                            ShortNavigationBarItem(
                                selected = pager.targetPage == index,
                                onClick = {
                                    if (index == 0 && pager.targetPage == 0) nav.homeTapped.tryEmit(Unit)
                                    scope.launch { pager.animateScrollToPage(index) }
                                },
                                icon = {
                                    BadgedBox(badge = { if (badge > 0) Badge { Text(if (badge > 99) "99+" else badge.toString()) } }) {
                                        Icon(if (pager.targetPage == index) item.on else item.off, item.label)
                                    }
                                },
                                label = { Text(item.label, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            // Every screen below the top one stays alive, so going back finds feeds where they were left.
            Box(Modifier.padding(padding)) {
                HorizontalPager(pager, Modifier.fillMaxSize(), key = { it }, userScrollEnabled = top == null) { page ->
                  CompositionLocalProvider(LocalScreenActive provides (top == null && pager.settledPage == page)) {
                    when (page) {
                        0 -> HomeScreen()
                        1 -> MessagesScreen()
                        2 -> WalletScreen(pendingWallet) { pendingWallet = null }
                        else -> AlertsScreen()
                    }
                  }
                }
                nav.stack.forEachIndexed { index, screen ->
                    key(index, screen) {
                      CompositionLocalProvider(LocalScreenActive provides (index == nav.stack.lastIndex)) {
                        Surface(
                            Modifier.fillMaxSize().graphicsLayer { alpha = if (index == nav.stack.lastIndex) 1f else 0f },
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            when (screen) {
                                is Screen.Thread -> ThreadScreen(screen)
                                is Screen.Profile -> ProfileScreen(screen.pubkey)
                                is Screen.People -> PeopleScreen(screen)
                                is Screen.Hashtag -> HashtagScreen(screen.tag)
                                is Screen.Compose -> ComposeScreen(screen.quote)
                                is Screen.Chat -> ChatScreen(screen.room)
                                Screen.NewMessage -> NewMessageScreen()
                                is Screen.RelayInfo -> RelayInfoScreen(screen.url)
                                Screen.Search -> SearchScreen()
                                Screen.Settings -> SettingsScreen()
                                Screen.Relays -> RelaysScreen()
                                Screen.AccountCheck -> AccountCheckScreen()
                                Screen.EditProfile -> EditProfileScreen()
                                Screen.Bookmarks -> BookmarksScreen()
                                Screen.Mutes -> MutesScreen()
                                Screen.Lists -> ListsScreen()
                                is Screen.ListFeed -> ListFeedScreen(screen.list)
                                is Screen.ListMembers -> ListMembersScreen(screen.list)
                                is Screen.ListsBy -> ListsByScreen(screen.pubkey)
                            }
                        }
                      }
                    }
                }
            }
        }
        // Opened by the launcher shortcut. What it reads is opened like any other link.
        if (scanning) {
            QrScanner({ scanned ->
                scanning = false
                val text = scanned.trim()
                val opens = text.startsWith("nostr+walletconnect:") ||
                    Nip19.decode(text).let { it is Entity.Profile || it is Entity.Note || it is Entity.Address }
                if (opens) deepLink.value = text else nav.say(str(R.string.not_a_nostr_code))
            }) { scanning = false }
        }
        // Text shared from another app, to highlight (NIP-84).
        shared?.let { PageHighlightSheet(it) { shared = null } }
    }
}
