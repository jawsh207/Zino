# Zino

A small, fast Nostr client for Android, built with Kotlin and Jetpack Compose in Material 3 Expressive. Colors come from the system. Needs Android 16 or later.

The name comes from *struzzino*, Italian for a baby ostrich, cut down to its last four letters. Say it ZEE-no.

## Screenshots

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="200" alt="Trending"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="200" alt="A thread"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="200" alt="Wallet">

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="200" alt="Create an account or sign in with a key or a signer">

Taken on an emulator by the Screenshots workflow (`.github/workflows/screenshots.yml`).

## What it does

- Home feeds: Following (outbox model), Trending, Global and your own relays
- Notes with comments, boosts and quotes, reactions and zaps
- Private messages, including encrypted photos, voice messages and files
- Voice messages: record up to a minute and post it, reply with it, or send it in a chat. The microphone is used only while you record.
- Lightning wallet through Nostr Wallet Connect
- Lightning invoices in posts and replies, made by your wallet or pasted in
- Image uploads, QR scanning and emoji reactions
- Search for posts, people, hashtags and lists
- Notifications, profiles, and follower and following lists
- Background notification checks every 15 minutes by default, through Android's own scheduler
- Bookmarks, drafts, content warnings, @mentions, reporting, video and link previews
- A follows-of-follows filter for Global and Trending
- Several accounts on one phone, each kept separate, switched from Settings, with notifications for all of them
- Muted words, hashtags and threads
- Payment addresses on profiles, like Bitcoin or PayPal
- Highlights, subjects on notes and named group chats; share a passage from your browser to Zino to highlight it
- Your unfinished note and your settings follow your account to other devices, encrypted to yourself
- Kinds Zino doesn't show can be opened in another app
- Lists of people and hashtags, each as a feed: make and edit your own, or follow lists and follow packs other people share
- Posts, reactions and messages made without a connection are kept and sent once it's back
- Long-press shortcuts on the app icon: New post, Messages and Scan QR code
- Home screen widgets: Write a post, Wallet balance, and the newest posts from people you follow
- Ready for translation: all text is in `strings.xml`, and Android's per-app language setting works

## Protocol

Zino implements the current form of each specification and writes no deprecated formats.

| NIP | Use |
|---|---|
| 01, 02 | Events, relays, follow lists |
| 05 | Verified addresses |
| 09 | Honoring deletions |
| 10 | Threads with marked `e` tags |
| 11 | Relay information: cost, access, features and limits |
| 14 | Subjects on notes, carried into replies, and chat names in private messages |
| 17, 44, 59 | Private messages: gift wraps and NIP-44 v2 encryption |
| 18 | Boosts and `q` tag quotes |
| 19, 21, 27 | Bech32 entities, `nostr:` links, inline references |
| 22 | Comments on kinds other than notes |
| 23 | Long-form articles |
| 24 | Metadata fields |
| 25 | Reactions |
| 30 | Custom emoji in notes, names and reactions |
| 36 | Content warnings |
| 37 | The unfinished note follows you to other devices, encrypted to yourself |
| 38 | Statuses on profiles, including what's playing |
| 39 | Accounts on other sites linked from a profile; GitHub ones are checked |
| 40 | Expiration |
| 42 | Relay authentication, only when a relay demands it |
| 45 | Follower counts |
| 46 | Remote signers |
| 47 | Nostr Wallet Connect, NIP-44 only |
| 49 | Encrypted key backup |
| 50 | Search |
| 51 | Mute list (people, words, hashtags and threads), bookmarks, search relays, follow sets, interest sets, follow packs and followed hashtags as feeds |
| 55 | External signer apps |
| 56 | Reports |
| 57 | Zaps, including split tags and receipt validation |
| 62 | Asking relays to erase everything you've posted |
| 65 | Relay lists and the outbox model |
| 66 | What relay monitors report about a relay, on its details screen, and relays they suggest adding |
| 67 | Asking relays for more only when they may have it, and fetching every message from relays that send them in parts |
| 68 | Picture posts |
| 71 | Video posts, normal and short |
| 77 | Negentropy: catching up on messages and notifications by comparing lists with relays |
| 78 | Settings that follow your account to other devices, encrypted to yourself |
| 84 | Highlights in feeds and notifications when your posts are highlighted, with the post, article or page they came from, and highlighting passages yourself, including from a browser through Android's share menu |
| 88 | Polls |
| 89 | Opening kinds Zino doesn't show in another app, the ones people you follow recommend first |
| 92 | Media attachments, with blurred previews while pictures load |
| A0 | Voice messages: playing them in feeds and threads, and recording your own |
| A3 | Payment addresses on profiles, opened in another app or copied |
| B7 | Blossom uploads and media server lists |

Not used on purpose: NIP-04, NIP-06, NIP-08, NIP-26, NIP-96 and relay lists inside kind 3.

## Staying small

- Beyond Compose, the only third-party libraries are libsecp256k1 for keys and signatures and the ZXing core for QR codes.
- WebSocket, ChaCha20, Bech32, NIP-44, the camera code, image loading, navigation and storage on the platform's SQLite are all in this repository.
- Google Sans Flex is reduced to its weight axis, from 3.9 MB to 280 KB.
- Signature checks are skipped only for events already verified in the session.
- Photos are re-encoded before upload, which removes EXIF data such as location.
- Sockets close shortly after the app leaves the screen. Between scheduled checks, nothing runs in the background.
- One APK per CPU architecture.

## How it's built

[ARCHITECTURE.md](ARCHITECTURE.md) maps the code: how screens, the database and relays fit together, and which file does what. [CONTRIBUTING.md](CONTRIBUTING.md) has the rules for changes, including keeping the code described.

## Testing on a device

`scripts/smoke.sh`, run by hand from Actions, signs in read-only with a public npub, so it publishes nothing.

## Build

```
./gradlew testDebugUnitTest assembleRelease
```

APKs land in `app/build/outputs/apk/release/`. CI also publishes them as an artifact on every push.

## Releases

Actions › Build release › Run workflow picks the next version, builds and signs the APKs, tags the commit and publishes a GitHub Release. Pushing a new `release-notes/vX.Y.Z.md` to `main` does the same with hand-written notes.

## Signing

CI needs four repository secrets (Settings › Secrets and variables › Actions). Without them, test builds use a temporary debug key and releases are refused.

| Secret | Value |
| --- | --- |
| `STRUTHIO_KEYSTORE_BASE64` | the keystore file, base64-encoded on one line |
| `STRUTHIO_KEYSTORE_PASSWORD` | keystore password |
| `STRUTHIO_KEY_ALIAS` | `struthio` |
| `STRUTHIO_KEY_PASSWORD` | key password, the same as the keystore password |

Keep the keystore and its password backed up privately. Android only accepts updates signed with the same key, and anyone holding it can sign APKs that install over Zino.

## Zapstore

Zino is set up for [Zapstore](https://zapstore.dev), the Nostr app store. `zapstore.yaml` is
the listing: where releases come from (each GitHub release's signed `Zino-vX.Y.Z-arm64-v8a.apk` and its notes)
and the text the store shows.

Releases reach Zapstore through **Actions › Zapstore publish**, run from a phone after each
release. It needs a signer app that holds your Nostr key, such as Amber or nsec.app:

1. In the signer, make a bunker connection and copy its `bunker://` link.
2. Here, under **Settings › Secrets and variables › Actions**, add it as a secret named
   `SIGN_WITH`. The same link works for every app and every run.
3. Open **Actions › Zapstore publish › Run workflow**, give your `npub` and run it. Keep the
   signer open: it asks you to approve the connection, within three minutes, then each
   signature.

The first run also claims the app for your key, signing Zapstore's claim with the release key
from this repository's secrets; the key never leaves the run. A claim lasts about two years.
The run builds Zapstore's own publishing tool, zsp, with one added file
(`.github/zapstore/ci_proof_signer.go`) that does that signing. A small patch beside it
(`zsp-signer.patch`) keeps a relay that is down from blocking the request to your signer. The listing shows on zapstore.dev a few minutes
after a run. **Dry run** checks everything (listing, APK, claim) without a signer and sends
nothing.

**Zapstore claim** does the claim alone, for the **Claim this app** button on zapstore.dev:
paste the message it asks you to sign into **Actions › Zapstore claim › Run workflow**, then
copy the `signature:` and `cert:` lines from the run's summary back into the claim dialog.

## License

Zino is licensed under the [Apache License 2.0](LICENSE). Bundled third-party work and its licenses are listed in [NOTICE](NOTICE).

The app carries these texts too, in `app/src/main/assets/licenses/`. When `LICENSE` or `NOTICE`
changes, copy it there as `LICENSE.txt` or `NOTICE.txt`.
