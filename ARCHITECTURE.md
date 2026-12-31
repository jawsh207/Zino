# How Zino works

This is a map of the code: what each part does, how the parts talk to each other, and where to look. Every source file also starts with a short description of its own.

All code lives in `app/src/main/java/app/struthio/nostr/`, in five folders:

| Folder | What's in it |
|---|---|
| `core/` | The Nostr protocol as plain Kotlin: events, keys, encryption, shareable codes, and reading post content. No Android code, so it's all unit tested. |
| `net/` | Talking to the outside world: relays, WebSockets, HTTPS, and the app log. |
| `data/` | The app's state and actions: the account, the database, feeds, messages, the wallet, uploads and notifications. |
| `ui/` | The screens, in Jetpack Compose. |
| `widget/` | The home screen widgets, drawn with Android's RemoteViews. |

## The big picture

```
 screens (ui/)  ──call──▶  Core (data/Core.kt)  ──▶  RelayPool (net/)  ──▶  relays
      ▲                        │      ▲                    │
      │                        ▼      └──── events ────────┘
      └──── redraw on ──  Store (SQLite)
            "changes"
```

1. Screens never talk to relays themselves. They call functions on **Core**, like `post`, `react`, `zap` or `sendMessage`, and read its state.
2. Core asks **RelayPool** for events. Every event that comes back is checked (id and signature) and handed to `Core.ingest`.
3. Events are stored in batches in **Store**, the SQLite database. After each batch, Core sends a signal on `changes`.
4. Screens read from the database through `liveQuery` (in `ui/Common.kt`), which runs its query again when `changes` fires. So what you see is always what's stored, and it shows up at once when the app opens, even offline.

`ZinoApp` keeps the list of accounts and one `Core` for the account in use. `MainActivity` is the only Android screen; `ui/App.kt` draws everything inside it. `Shortcuts.kt` holds the launcher shortcuts and the actions they and the widgets open the app with.

## Accounts

Each account on the phone has its own database, settings and secrets files (`data/Accounts.kt` names them), so accounts never see each other's messages, wallet or keys. The first account uses the file names Zino had before accounts existed, so updating keeps everything.

- **Switching.** `ZinoApp.switchTo` closes the current `Core` (its relays, subscriptions and network watch) and opens a new one on the other account's files. The activity draws the app inside `key(core)`, so every screen starts fresh for the new account. Signing out of the only account does the same with a new, empty one, so nothing of the old account is left in memory.
- **Adding** creates an empty account and switches to it, which shows sign-in. Sign-in can go back to the previous account, and the same person can't be added twice.
- **Signing out** clears that account. If there are others, it's removed and another one takes over. Its files are deleted a little later, once the closed `Core` has let go of them.
- **Notifications** are checked for every signed-in account (see Notifications below).

**Changes from other devices.** Your own lists, settings and unfinished note are fetched when the session starts, and again when the app comes back to the front or the network returns, if that's been more than ten minutes or never worked (`Core.catchUp`).

## Relays

`net/RelayPool.kt` keeps one connection per relay, opened only while something needs it and only while the app is on screen. Connections close shortly after the app goes away.

- **Subscriptions.** A `Subscription` asks some relays for events matching some filters. Requests go out one at a time and only a few stay open per relay, because relays limit both.
- **Posting.** `publish` sends an event to a set of relays and collects each one's answer.
- **Sign-in (NIP-42).** Only when a relay demands it. Requests waiting on sign-in are sent again once it succeeds; one still refused after that isn't tried again.
- **Failing relays rest.** A relay that keeps failing, refuses us or rate-limits us is left alone for a while, so a dead relay doesn't slow everything down. A failure while the phone has no network doesn't count against any relay. A relay that answers with an HTTP error (a 503, say) keeps its pause through a network change, since its server was reached. One that turns us away, isn't a relay at all, has a name that no longer exists, or gives server errors try after try rests for half an hour, then twice as long each time after that, up to a day. Those rests are kept in `net/RelayStats.kt`, so they survive a restart, and end once the relay lets us in, including from a relay screen check. After a failed try, a relay isn't dialled again for a few seconds, however many requests want it.
- **Relays that won't take posts.** A relay that refuses a post with `restricted:`, or with `blocked:` and a reason like payment or writes being off, isn't sent more posts for half an hour. Posts to it fail at once with what it said. Our relay list (kind 10002) goes only to the inboxes of tagged people that took the post. Only posts, replies, boosts, reactions and the like are sent to the people they tag (`Kind.ADDRESSED`): a mute list, follow list or report names people without being for them.
- **Is it what was asked for?** An event that doesn't match the request it answers is dropped (`Filter.matches`), so a relay can't pass off one person's event as another's.
- **Has the relay sent everything? (NIP-67)** A relay may add `finish` or `more` to its end of stored events, which `completeness` reads. A feed doesn't ask a relay that said `finish` for older posts again until it's refreshed. The private message inbox wants everything, so unless a relay says `finish`, `RelayPool.older` asks for older messages page by page until one brings nothing older, up to 20 pages; many relays stop at a few hundred without saying so. Which relays have been read to the end is remembered (`dm_history`), so if the app closes partway through, the next start asks for everything again instead of only what is new. Hints after a reconnect are ignored, as only newer events were asked for.
- **Reconnects** ask only for what's newer than what the relay already sent.
- **Checking the network on return.** Android can hold back network news while the app sits frozen in the background, so on coming to the front (and on pull to refresh) `Core.checkNetwork` asks Android directly and tells the relays, rather than trusting what they last heard.
- **Relays that can't do something** aren't asked again that session: one that answers COUNT with a notice about an unknown command, or that says it accepts no requests at all (a write-only relay).
- **Data use and uptime** per relay are counted in `net/RelayStats.kt` and shown on the relay screens.
- **Relay monitors (NIP-66).** A relay's details screen also asks the lookup relays for monitors' kind 30166 reports on it from the last two days. `core/Monitors.kt` sums them up, one report per monitor: how many saw it, the middle time to connect, and whether most say it needs payment or sign-in. They're shown, not stored. The relay screen also suggests relays to add from monitors' reports of the last three hours: ones at least two monitors saw, on the open internet, that most say are free and open without sign-in, most seen and quickest first.
- **Not now or no?** When a post fails, `PublishResult.retryable` says whether trying later could help: no relay answered, the connection dropped, or the answers were "rate-limited:" or "error:" (NIP-01). An outright refusal like "blocked:" is shown as an error instead.

- **Comparing lists (NIP-77).** `RelayPool.missing` runs negentropy (`core/Negentropy.kt`) with one relay: the two sides trade fingerprints of ranges of events until each knows what the other lacks, without sending the events. It returns the ids Zino is missing, or null if the relay doesn't support it, so the caller can fall back to a plain REQ. Many relays run software that can do this but have it turned off; they answer with a notice, which ends the run at once. That relay is then remembered in `net/RelayStats.kt` for a week and not asked again, so it gets a plain REQ straight away. Notices from relays are kept in the relay's problem list.

`net/WebSocket.kt` is Zino's own WebSocket client (TLS, handshake, frames), so no networking library is needed. The only libraries Zino uses beyond Compose are libsecp256k1, for keys and signatures, and ZXing, for QR codes.

## Which relays to ask

- **Your relays** come from your relay list (NIP-65), with Zino's defaults when you have none.
- **The Following feed uses the outbox model.** `Core.outbox` picks the fewest relays that reach everyone you follow, using each person's own write relays, so their posts are found where they publish them.
- **Messages** go to each person's messaging relays (kind 10050).
- **Search** and **profile lookup** have their own relay lists, which you can edit.

## Storage

`data/Store.kt` is a SQLite database with these main tables:

- `events`: every event kept, with replaceable events reduced to their newest version
- `refs`: an index of tag values, for finding replies, reactions, zaps and votes
- `zaps`: checked zap receipts
- `dms`, `dm_reactions`: decrypted private messages and their reactions
- `room_subjects`: the newest name of each conversation
- `wraps`: which gift wraps were already opened, and when they were made
- `outbox`: signed events waiting for a connection, or being sent right now
- `addresses`: which Nostr addresses (NIP-05) were checked, and when, so sites aren't asked at every start
- `reads`: what you've already seen, for unread markers

Events with more than about 1.9 MB of text are never stored: Android can't read a row that big back.

The cache is pruned at start past the newest 20,000 events: ordinary events from people you don't follow go first, and posts by people you follow go after 90 days. Your own events, bookmarks (private ones too) and deletions always stay. Profiles, lists and articles replace themselves; those by people you neither follow nor chat with are kept to the 5,000 stored last. Pictures, video stills, link previews and relay details on disk each have a size limit.

Deletions (NIP-09) remove the events they point at, by id or, for addressable events like lists, by address (every version up to the deletion's time), but only when the author matches. A deletion that arrives first also stops the deleted event from being stored later.

**Settings on every device (NIP-78).** Link previews, video embeds, the trusted network filter, notifications for replies to other people, the starting zap amount and the lookup relays follow the account to other devices. `data/SyncedSettings.kt` packs them, and Core saves them in a kind 30078 event (`d` tag `zino/settings`), encrypted to yourself, five seconds after the last change. On start the newest one is fetched with your other lists and taken up if it's newer than what the phone has. Settings about the phone itself, like how often to check for notifications, stay on it. Read-only accounts keep everything on the phone. The save is sent straight to your relays rather than kept for later; one that couldn't go is tried again when the next session starts. With a signer app, it's only sent if the app allows it without asking, so a save you didn't ask for never pops up a prompt (drafts work the same way).

**Drafts on every device (NIP-37).** The unfinished new note is kept on the phone as it's typed. When the writing screen is left, Core sends it to your relays as a kind 31234 draft, encrypted to yourself and set to expire after 90 days, so another device picks it up on start if it's newer than its own. Replies, quotes and chat messages not sent yet are kept too, only on the phone (`Core.unsentText`, `KeepUnsent` in `ui/Common.kt`). Chosen @names are kept in it as links to the people (`NoteDraft.stored` in `ui/Composer.kt`) and turn back into names when it's opened. Once per visit rather than per keystroke, so a signer app that asks before signing asks only then. Pressing Post forgets the draft at once, so leaving meanwhile can't offer it for posting again, and it comes back if posting fails. Once posted, an empty draft is sent, which NIP-37 reads as deleted. Drafts go to your private relays (kind 10013) when you have them, otherwise to your own relays, which only see ciphertext.

Secrets, like your private key and wallet link, are not in the database. `data/Secure.kt` encrypts them with a key kept in Android's hardware Keystore. A private key pasted in the wrong place goes nowhere: `Core.publish` refuses anything with one in it, a chat asks first, and the people and post searches (`rememberPeople`, `SearchScreen`) don't send it to relays (`holdsPrivateKey` and `looksLikePrivateKey` in `core/Nip19.kt`). The windows that show your key or its backup can't be captured in screenshots or the recent apps view.

## Feeds

`data/Feed.kt` runs one scrolling list of posts. Each kind of feed (Following, Trending, Global, your relays, a profile, a hashtag, search, bookmarks) decides which relays to ask and what to keep.

A feed:
1. shows what's stored straight away: Following from the people you follow, Global and Relays from the posts first seen on those relays, Trending from the last list it worked out,
2. asks relays for anything newer and keeps listening,
3. loads older posts as you near the end of the list.

One answer holds only so many posts, so after some time away the newest ones may not reach back to what's stored. A feed notes such a gap for each relay (`Gap` in `data/Feed.kt`) and asks for the posts in it, page by page, as you scroll near them. For Following it also remembers up to when it was complete (`following_synced`), since single posts get stored in other ways too, like the widget's check.

A feed says "Nothing here yet" only after its relays have answered (or 10 seconds have passed), not while they're still loading. The Home tab's feeds are kept in `Core.homeFeeds`, so switching tabs and coming back shows the same posts.

New posts that arrive while you're scrolled down wait behind the "new posts" pill in `ui/Home.kt`.

**Lists (NIP-51).** Your follow sets (kind 30000), interest sets (kind 30015) and followed hashtags (kind 10015) are fetched with your other lists and kept in `Core.lists`, private entries included when they can be opened without a prompt (`core/Lists.kt` reads them). On Home, the Lists pill beside the other feeds opens a row of them, each shown as a feed right there; Manage lists leads to the Lists screen: a follow set uses the outbox model like Following, and hashtags are asked from your read relays and the defaults. The + on the Lists screen starts a set of people or hashtags, or follows a hashtag. A list's own screen adds and removes entries, renames it and deletes it. Someone can also be added from their profile's menu, and a hashtag followed from its page. Each change starts from the newest copy on your relays. Zino changes only public entries; private ones show with a lock. Empty sets without a title, which some apps use for notes of their own, and the old "mute" set are left out (`UserList.shown`).

**Other people's lists.** Follow sets, interest sets and follow packs (kind 39089) by others can be opened from a profile's menu, a link or quote in a post, or search, and followed. No NIP says how to follow a list, so Zino keeps the addresses with your synced settings (`followed_lists` in `data/SyncedSettings.kt`, encrypted, NIP-78) and nothing public shows it. `Core.followedLists` holds the lists, fetched again each session, so the feed changes when the author changes the list.

**Search.** While you type, `ui/Search.kt` suggests a search of posts, the hashtag, your lists and people. Submitting it shows Posts, People and Lists tabs. Posts and people come from the database and your search relays (NIP-50). Few relays search lists, so the newest follow packs on the default relays are also fetched and matched by title and description on the phone.

Trending counts reactions and boosts from the last day. With the trusted network setting on, Global and Trending only show people you follow and the people they follow. That network is worked out once a day from the follow lists of the people you follow. Those lists are heavy, so they're asked from the lookup relays first, and from general relays only for the lists the lookup relays didn't have.

## Posts

The rules for reading a post are in `core/`:

- `Protocols.kt` finds links, hashtags, mentions, pictures, videos, invoices, polls and threads in a post.
- `Posts.kt` reads picture posts, video posts, articles and note subjects (NIP-14). A reply to a note with a subject keeps it, with "Re: " in front.
- `Markdown.kt` reads article text.

Highlights (NIP-84) show in feeds like posts: what the highlighter said, the marked passage beside a bar, and the post or article it came from as a quote card, or a link to the web page. Replies to them are comments (NIP-22). To make one, a passage is selected and copied in an article (whose text is selectable) or a note, then Highlight in the post's menu fills it in, with the paragraph around it as context and an optional comment.

Pictures in a post show as a grid (`ImageGrid` in `ui/Note.kt`): one on its own, two side by side, three as one large and two small, four or more two by two, with a "+N" tile in feeds. Links with no file ending and a long hash-like name, as Blossom servers give, are checked once for their type when link previews are on, and shown as pictures if they are.

Kinds Zino doesn't draw itself (anything outside `Kind.DRAWN`) show their summary and content, when they have any that's readable, and an "Open in another app" button (NIP-89). Its sheet offers an app on the phone, through the `nostr:` link and Android's chooser with Zino left out, and the web apps that announce they handle that kind (kind 31990), those recommended by people you follow (kind 31989) first. `core/Handlers.kt` reads and ranks them; they're asked fresh each time, not stored.

**Comment counts** are the replies under a post at any depth, as its thread shows them (`Store.stats`): replies hidden by a mute or past their expiry time (NIP-40) aren't counted, nor are likes and boosts from muted people, and the counts are worked out again when a mute changes. Some apps name only the post they answer, not the one that started the thread. `Store.thread` follows those replies down, and `Core.loadThread` follows them up to find the start. `threadOrder` in `core/Protocols.kt` puts every reply somewhere, even when what it answers is hidden or hasn't arrived.

**Opening a reply** shows what it answers above it, whatever kind that is: an app listing or anything else Zino doesn't draw gets its name, description and Open in another app. `Core.storedThread` adds that post even when a comment names an older version of it, going by its address. A comment on an app listing may name the key of whoever listed the app before its developer did; `takenOverAddress` then looks under the account the comment says it's by. The view starts at the answered post, and the opened reply is marked in the unread colour for a few seconds. When the post can't be found, the reply says so and offers Retry. Long posts are cut with Show more under them (`FoldedText` in `ui/Note.kt`), as a tap in a thread picks a post to reply to.

Payment addresses (NIP-A3, kind 10133) show as chips on a profile, read by `core/Payments.kt`. Tapping one shows the whole address, to copy or open in another app; Zino doesn't pay them itself. Yours are edited with the rest of your profile, and only what you added or removed changes on the newest copy from your relays.

The screens that draw posts are `ui/Note.kt` (every post card), `ui/Thread.kt` (a post and its replies), `ui/Article.kt`, `ui/Poll.kt`, `ui/Invoice.kt`, `ui/Embed.kt` and `ui/Viewer.kt`.

Videos play in `NetVideoView` (`ui/Viewer.kt`): Android's `MediaPlayer` drawn on a `TextureView`. Its controls (`VideoControls`) are drawn in Compose inside the card, so they scroll with it; Android's `MediaController` floats in a window of its own and stays put. A video stops once less than a fifth of its card is on screen, when the screen changes, or when the app is left. It isn't `VideoView`, which resets its player on the main thread when a video scrolls away. That reset waits for the media server to drop its connection, and on a bad network that waits behind a stuck name lookup, long enough for Android to close the app as not responding. Opening the address, attaching the picture and the final release all run on a thread of each video's own. A video Android refuses before it starts is tried once more through `net/RepairedVideo.kt`, which fetches it in pieces and clears flags in its header that some tools, like X's, set wrongly (`core/Mp4.kt` finds them). If it still fails, the card says so and offers Retry or another app, and the error is in the logs.

## Sending without a connection

Everything sent through `Core.publish` or `deliver` goes in the `outbox` table as soon as it's signed and comes out once a relay takes it, so closing Zino or switching account halfway doesn't lose it, and sending it again is the same event. Until it's signed, the text itself is put aside (`Core.holdText`, `sendHeld`) and goes back where it was written if Zino is closed. When a post, reaction, vote or message can't reach any relay for now, `Core.publish` (or `deliver`, for messages) keeps the signed event in the `outbox` table and shows it in the app as if sent. A snackbar says it will go out later.

`Core.sendWaiting` sends what's waiting:
- when the network comes back,
- when the account's session starts,
- every two minutes while the app is open and something is waiting,
- and during each background notification check.

If an event still can't go and no relay is connected, it stops there, since the phone is likely offline. If other relays are connected, only that event waits and the rest go ahead. A reply or reaction sent this way also goes to the inboxes of the people it tags, and stays in the table until it has. Events that every one of their relays refuses (not one that's offline, or wants a sign-in the signer can't give from the background) are given up on, and so is anything still unsent after three days: `Core.giveUp` takes a post back out of the app, puts its text back where it was written, and says so once Zino is open. The exact same signed event is sent each time, so a relay that got an earlier try keeps only one copy.

## Private messages

Sending, like everything that changes something, runs in Core's scope rather than the screen's, so leaving a chat right after tapping Send doesn't stop it halfway.

These use NIP-17, and the code is in `data/Core.kt` (`deliver`, `sendMessage`, `receiveWrap`) and `ui/Messages.kt`.

**Sending.** A message starts as an unsigned "rumor" (kind 14 for text, 15 for a file, 7 for a reaction). For each person in the chat, the rumor is sealed and gift-wrapped (NIP-59), encrypted with NIP-44, and sent to that person's messaging relays. You get a wrapped copy too, sent to your own messaging relays, so the message shows on your other devices.

**Receiving.** Gift wraps addressed to you are opened once, then stored as plain messages on the phone. Each wrap's id and time are remembered, so it's never opened twice.

**Catching up.** On start, Zino compares the wraps it has from the last few days with each messaging relay (NIP-77), fetches only the missing ones by id, then listens for new ones. Notifications catch up the same way over two weeks, through the same helper (`Core.compareAndFetch`). Relays without NIP-77 are asked the old way, from a few days before the last message, which downloads some messages again.

**Files** are encrypted before they're uploaded, and decrypted only in memory when shown.

**Chat names.** A message can carry a `subject`, which names the chat; the newest one counts (`Store.setRoomSubject`). NIP-17 has no event for renaming alone, so renaming a chat in `ui/Messages.kt` waits and goes out with your next message. Messages opened before names were kept are opened once more after the update to find their names (as was done once before for replies and reactions), except with a remote signer, where each would be a round trip to it.

## Signing

`core/Event.kt` defines `Signer`. Everything that signs or encrypts goes through it, so the rest of the app doesn't care where the key is. There are four kinds:

| Kind | Where the key is | File |
|---|---|---|
| Local key | On the phone, encrypted by the Keystore | `core/Event.kt`, `data/Secure.kt` |
| Signer app (NIP-55) | In an app like Amber | `data/Secure.kt` |
| Remote signer (NIP-46) | In another app or service, reached over relays | `data/RemoteSigner.kt` |
| Read-only (npub) | Nowhere: browsing only | `core/Event.kt` |

Password-protected key backups (NIP-49, `ncryptsec`) are in `core/KeyBackup.kt`.

## Wallet and zaps

The wallet uses Nostr Wallet Connect (NIP-47) and lives in `data/Wallet.kt` and `ui/Wallet.kt`. Zino holds no money. It sends encrypted requests to your own wallet over relays. A wallet link opened from another app or page asks before it's used, as does paying an invoice, with its amount and note. Payments run in Core's scope, so leaving the screen doesn't lose how they went; `Core.paidInvoices` holds the ones on their way or paid.

A zap (NIP-57) works like this: `Core.zap` gets an invoice from the recipient's lightning address (`net/Lnurl.kt`), then pays it through the wallet. A post with zap splits gets one invoice per person, each for their share. If no wallet is connected, the invoice opens in a wallet app instead; a split zap lists its invoices, to open one at a time.

A wallet can stay silent after a payment was sent. Zino then asks it (`lookup_invoice`), and if that doesn't settle it, says the payment may have gone through. Trying the same zap or lightning address again uses the same invoice while it's valid (`Wallet.payFor`), as an invoice can only be paid once, and a split zap that stopped halfway pays only the shares left.

An invoice can also go out in a post or reply. `InvoiceSheet` in `ui/Invoice.kt` asks the wallet for one that lasts a week (NIP-47 `make_invoice`), or takes one pasted from another app. It's added to the end of the text, where Zino and other apps show it as an invoice.

Zap receipts only count after they're checked against the key of the lightning service that issued them.

## Notifications

**What each says.** Apps tag everyone in a conversation on every reply, so a tag alone isn't a mention. `Alert.tie` in `data/Store.kt` tells apart a reply to you, your name in the text, a quote of your post, a reply elsewhere in a thread you started or are in (shown with who it answers), and a bare tag. The last two (`Alert.aside`) can be turned off in Settings, which `Core.visibleAlerts` applies to the list, the unread count and Android's notifications alike.

Zino uses no push service. `data/Notifier.kt` asks Android's JobScheduler to run a short check every so often (15 minutes by default). There's one job for the whole app, set to the most frequent interval any signed-in account wants; each account skips runs that come sooner than its own setting, and an account with checks off is never checked. Each check runs `Core.backgroundCheck`:

1. connect to relays,
2. look for new replies, mentions, reactions, zaps, highlights of your posts and messages (and new posts for the Following widget, if one is placed),
3. show notifications,
4. disconnect.

Message notifications never say who sent the message or what it says. A sensitive post only shows as "Sensitive content". Only messages written since the last check count, so messages opened again after an update don't show up as new, and none from muted people.

**Every account.** `ZinoApp.checkAllAccounts` runs the check for the account in use and, side by side, for each other signed-in account through a short-lived `Core` of its own, closed afterwards. Each account has its own summary and message notifications, so one can't replace another's. With more than one account, each notification names its account, and tapping one switches to that account first (`Notifier.EXTRA_ACCOUNT`).

**Shrinking the database.** Android's SQLite trims the database file as rows are deleted (auto-vacuum), so space from cleanups mostly comes back by itself. As a safety net, at most once a week a background check runs `Store.compactIfWasteful`: if 8 MB or more of empty space is left inside the file anyway, it rebuilds the file (VACUUM). That runs in the background because the rebuild would slow the app down while it's open.

## Shortcuts and widgets

**Sharing into Zino.** Zino shows up as "Highlight on Zino" when text is shared from another app, like a passage selected in a browser. `Shortcuts.linkOf` turns the shared text into a `zino://highlight` link, and `ui/App.kt` opens a sheet with the passage and the page's address split out of it (`parseShared` in `core/Posts.kt`; browsers send the address after the text, often as a link to the passage, which is cut back to the page). The highlight names the page with an `r` tag (NIP-84).

**Long-press shortcuts.** Holding Zino's icon offers New post, Messages and Scan QR code. `Shortcuts.install` adds them from code each time the app starts, replacing them only when their names change, since a shortcut written in XML must name the package and test builds have a `.debug` one. Each opens `MainActivity` with an action, which `Shortcuts.linkOf` turns into a `zino:` link (`zino:compose`, `zino:messages`, `zino:scan`, `zino:wallet`). It travels to `ui/App.kt` through the same `deepLink` as a `nostr:` link. Scan QR code opens the scanner over the app and opens what it reads like any other link: a profile, a post or a wallet connection.

**Widgets** are plain app widgets (`AppWidgetProvider` and `RemoteViews`), not Jetpack Glance, so they need no library. They show the account in use and never go to the network themselves:

| Widget | File | Shows |
|---|---|---|
| Write a post | `widget/ComposeWidget.kt` | A pill with Zino's logo and a pencil, on a see-through background, that opens a new post |
| Wallet | `widget/WalletWidget.kt` | The last balance the wallet gave, when, and an eye button that hides it. Tapping opens the Wallet tab. |
| Following | `widget/FeedWidget.kt` | The newest 20 stored posts from people you follow, without muted ones; a post marked sensitive only says so. Tapping a post opens it; the pencil writes a post. |

- **Redrawing.** `Widgets.update` (in `widget/Widgets.kt`) redraws them all when the app goes to the background, when the account changes, when the wallet answers or is removed, and after each background check.
- **The balance** is saved in the account's settings by `Wallet` each time the wallet answers `get_balance`, since asking the wallet means relays and a wait. Hiding it is a setting of the widgets, not of an account.
- **The Following list** is read from the database by `FeedService`, which Android runs in Zino's process. Profile pictures come only from the picture cache, so anyone whose picture was never shown gets a plain circle. While a Following widget is placed, each background check also asks up to four relays for posts newer than the newest one stored (`Core.fetchWidgetFeed`), picking them from relay lists already on the phone. So the widget keeps up while the app is closed, but only as often as checks run, and not at all with checks turned off.
- **Previews** in the launcher's widget list show sample content, drawn from `res/layout/widget_*_preview.xml` in the phone's own colours (Write a post uses its real layout, which has nothing to fill in).
- **Taps** carry the account (`Notifier.EXTRA_ACCOUNT`), so a widget tap opens that account even if another is in use by then.

## Muting

The mute list (NIP-51, kind 10000) can hold people (`p`), words (`word`), hashtags (`t`) and threads (`e`), in public tags or in its encrypted private part. `Core.applyMutes` reads all four. A signer app or remote signer can be out of reach, so the private part it last opened is remembered, and `Core.reopenLists` tries again when Zino comes to the front. Private messages from muted people are stored but not shown, so unmuting brings them back. `Core.hides` says whether a post is hidden: by a muted person, by a muted hashtag in its tags or text, by a muted word, as a boost of a muted person, or by a muted thread: the muted post itself and anything whose `e` or `E` tags name it, which covers every reply when the thread was muted at its first post. Words match whole words, ignoring case, so muting "art" doesn't hide "start". Feeds, Trending, threads (except the post you opened) and notifications all leave hidden posts out. A quote of a hidden post is covered until it's tapped. Opening a muted thread, from a link for example, still shows its replies. A post's menu mutes or unmutes its thread, at the post that started it. `ui/Mutes.kt` adds and removes words and hashtags, and lists muted threads to open or unmute; new mutes go on the public part of the newest mute list from your relays, keeping everything else on it. Unmuting a person, word, hashtag or thread takes it out of both the public and the private part (`Core.withoutMutes`), since other apps often mute privately. A mute list, bookmark list or list of people or hashtags whose private part is in the old NIP-04 form is never written again: `Core.refuseOldFormat` stops the change and says why, as Zino can't read that part and would lose it or publish the old form once more.

## Media

- **Uploads.** `data/Media.kt` uploads to Blossom servers (NIP-B7). Photos are turned upright and re-encoded first, which removes location and other hidden details.
- **Blurred previews.** Posts can include a blurhash for each picture in its imeta tag (NIP-92). `core/Blurhash.kt` paints it as a tiny picture, which `NetImage` stretches over the picture's space until the real one has loaded.
- **Voice messages (NIP-A0).** `ui/Voice.kt` plays kind 1222 voice posts and kind 1244 voice replies (tagged like NIP-22 comments, so they sit in threads with them), drawing the waveform from the imeta tag when there is one. Recording uses Android's `MediaRecorder`: AAC in an .m4a file, up to a minute, with the level sampled ten times a second as the waveform. The file waits in the cache only until it's sent. From the writing screen it's uploaded and posted as kind 1222; from the + beside the reply box it goes as a kind 1244 reply, under notes too; in a chat it goes as an encrypted file message (kind 15), and is decrypted into memory to play. The player is made, prepared and released on a thread of its own, for the same reason as videos.
- **Downloads.** Pictures are fetched with `net/Http.kt`. They're cached on disk, and decoded pictures are kept in memory (`Images` in `ui/Common.kt`).

## Text and languages

Every word Zino shows lives in `app/src/main/res/values/strings.xml`. Code asks for text with `str(R.string.name)`, or `plural(R.plurals.name, count)` for text that changes with a number. Both are in `Texts.kt`, and unlike Compose's own `stringResource` they work anywhere: in click handlers, in Core's error messages and in notifications.

A translation is a copy of that file in a `values-xx` folder, like `values-de`. Android then picks the language from the phone's settings, or from Zino's own entry in the system's per-app language setting. Changing the language redraws everything in place (`LocalLanguage` in `MainActivity`), so open screens stay open; text must be looked up while drawing, never kept in a top-level `val`.

`core/` has no Android, so its few words are written in English with `words("…")` and swapped for the phone's language through the table in `Texts.kt`. What relays say about themselves, technical errors and the account check report stay in English.

## Screens

`ui/App.kt` holds the four tabs (Home, Messages, Wallet, Notifications) and a stack of screens opened on top of them (`Screen` and `Nav`).

| Screen | File |
|---|---|
| Home feeds, search bar | `ui/Home.kt` |
| Post cards, zap sheet | `ui/Note.kt`, `ui/NoteMenu.kt` |
| Threads, hashtags, writing a post | `ui/Thread.kt`, `ui/Composer.kt`, `ui/Attach.kt` |
| Profiles, follow lists | `ui/Profile.kt` |
| Search | `ui/Search.kt` |
| Messages and chats | `ui/Messages.kt` |
| Wallet | `ui/Wallet.kt` |
| Notifications | `ui/Alerts.kt` |
| Relays and relay details | `ui/Relays.kt` |
| Settings, accounts, profile editing, sign-in | `ui/Settings.kt` |
| Muted words, hashtags and threads | `ui/Mutes.kt` |
| Lists, their feeds and what's in them | `ui/Lists.kt` |
| QR scanning and codes | `ui/Qr.kt` |
| Voice message player and recorder | `ui/Voice.kt` |
| Theme, fonts, colours | `ui/Theme.kt` |
| Shared pieces (avatars, images, rows, times) | `ui/Common.kt`, `ui/Bars.kt` |

## Tests and checks

- **Unit tests** are in `app/src/test/`. They cover the protocol code in `core/` (using the published NIP test vectors where they exist), and the relay pool, WebSocket client and relay stats in `net/`. Tests in `data/` run with Robolectric, which gives them Android's real SQLite on the computer. They cover the database (replaceable events, deletions, counts, messages, the outbox), accounts, opening gift wraps, and keeping posts made without a connection. `ShortcutsTest` checks which links the launcher shortcuts open.
- **Device checks** are in `scripts/`. They run by hand from GitHub Actions on an emulator and sign in read-only, so they never publish anything:
  - `smoke.sh` walks through the main screens.
  - `kinds-check.sh` checks how the different post kinds are drawn.
  - `embed-check.sh` checks video embeds.
  - The Negentropy check workflow compares a list of public notes with a real relay (relay.nostr.net by default), to make sure Zino's NIP-77 matches what relays run.
- **`docs-check.py`** runs on every push and fails the build if a file, class or function has no description. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Publishing on Zapstore

Releases also go to Zapstore, the Nostr app store, by hand from the Actions tab.
`zapstore.yaml` is the store listing. `.github/workflows/zapstore-publish.yml` builds Zapstore's
publishing tool with one added file, `.github/zapstore/ci_proof_signer.go`, which signs the app's
claim with the release key from the repository's secrets, and publishes the newest release
signed through a bunker (the `SIGN_WITH` secret). `.github/workflows/zapstore-claim.yml` signs
a claim message from zapstore.dev on its own. `.github/zapstore/zsp-signer.patch` keeps a
relay that is down from blocking the request to the signer. See the README's Zapstore section.

The store pictures are taken by the Screenshots workflow (`.github/workflows/screenshots.yml`),
run by hand: it walks through the app on an emulator (`scripts/screenshots.sh`, signed in read-only with a public npub, so nothing is published) and pushes the pictures to the
`screenshots` branch. The ones chosen are kept in `fastlane/metadata/android/en-US/images/`.
