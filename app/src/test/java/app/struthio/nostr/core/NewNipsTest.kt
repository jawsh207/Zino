package app.struthio.nostr.core

import app.struthio.nostr.data.RemoteSigner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewNipsTest {
    private val signer = LocalSigner(Keys.generate())

    private fun event(kind: Int, tags: Tags, content: String = "", at: Long = 1700000000) =
        signer.signNow(Draft(signer.pubkey, at, kind, tags, content))

    // NIP-68

    @Test
    fun picturePostsShowTheirImetaPictures() {
        val e = event(
            Kind.PICTURE,
            listOf(
                listOf("title", "Coast"),
                listOf("imeta", "url https://a.example/1.jpg", "m image/jpeg", "dim 3024x4032"),
                listOf("imeta", "url https://a.example/2.png", "m image/png"),
                // Not a type NIP-68 accepts.
                listOf("imeta", "url https://a.example/3.svg", "m image/svg+xml"),
            ),
            "A walk",
        )
        val pics = pictures(e)
        assertEquals(listOf("https://a.example/1.jpg", "https://a.example/2.png"), pics.map { it.url })
        assertEquals(0.75f, pics[0].aspect!!, 0.001f)
        assertEquals("Coast", titleOf(e))
    }

    // NIP-71

    @Test
    fun videoPostsPreferMp4AndKnowShortOnes() {
        val e = event(
            Kind.VIDEO,
            listOf(
                listOf("title", "Talk"),
                listOf("imeta", "url https://v.example/720.m3u8", "m application/x-mpegURL", "dim 1280x720"),
                listOf("imeta", "url https://v.example/1080.mp4", "m video/mp4", "dim 1920x1080", "image https://v.example/1080.jpg", "duration 65.5"),
                listOf("imeta", "url https://v.example/en.mp3", "m audio/mp3"),
            ),
        )
        val video = videoPost(e)!!
        assertEquals("https://v.example/1080.mp4", video.url)
        assertEquals("https://v.example/1080.jpg", video.thumbnail)
        assertEquals(65.5, video.seconds!!, 0.001)
        assertFalse(video.portrait)
        val short = event(Kind.SHORT_VIDEO, listOf(listOf("imeta", "url https://v.example/s.mp4", "m video/mp4")))
        assertTrue(videoPost(short)!!.portrait)
        // Editable videos may give the length as its own tag.
        val editable = event(Kind.EDITABLE_VIDEO, listOf(listOf("d", "x"), listOf("imeta", "url https://v.example/e.mp4", "m video/mp4"), listOf("duration", "30")))
        assertEquals(30.0, videoPost(editable)!!.seconds!!, 0.001)
        assertEquals("1:05", formatDuration(65.5))
        assertEquals("1:02:09", formatDuration(3729.0))
    }

    // NIP-23

    @Test
    fun articlesReadTheirMetadataAndAddress() {
        val e = event(
            Kind.ARTICLE,
            listOf(listOf("d", "lorem"), listOf("title", "Lorem"), listOf("summary", "Short"), listOf("image", "https://a.example/i.jpg"), listOf("published_at", "1296962229")),
            "# Heading\n\nBody",
        )
        val info = article(e)!!
        assertEquals("Lorem", info.title)
        assertEquals("Short", info.summary)
        assertEquals(1296962229L, info.publishedAt)
        assertEquals("30023:${signer.pubkey}:lorem", addressOf(e))
        // Without a title, the first line stands in.
        assertEquals("Heading", article(event(Kind.ARTICLE, listOf(listOf("d", "y")), "# Heading\n\nBody"))!!.title)
    }

    @Test
    fun commentsOnArticlesNameTheirAddress() {
        val a = event(Kind.ARTICLE, listOf(listOf("d", "lorem"), listOf("title", "Lorem")), "Body")
        val (kind, tags) = replyTags(a, "wss://r.example")
        assertEquals(Kind.COMMENT, kind)
        assertTrue(tags.any { it.getOrNull(0) == "A" && it.getOrNull(1) == addressOf(a) })
        assertTrue(tags.any { it.getOrNull(0) == "E" && it.getOrNull(1) == a.id })
        assertTrue(tags.any { it.getOrNull(0) == "K" && it.getOrNull(1) == "30023" })
        // A comment naming its root only by address still finds its thread.
        val byAddress = event(Kind.COMMENT, listOf(listOf("A", addressOf(a)), listOf("K", "30023"), listOf("a", addressOf(a)), listOf("k", "30023")), "Nice")
        assertEquals(addressOf(a), threadRef(byAddress).root)
    }

    @Test
    fun markdownCoversArticleBasics() {
        val blocks = Markdown.parse(
            """
            # Title

            Some **bold** and *italic* text, with `code` and a [link](https://a.example).
            It continues on the next line.

            > A quote

            - one
            - two
              - nested

            1. first

            ```
            let x = 1
            ```

            ![alt](https://a.example/p.png)

            ---
            """.trimIndent(),
        )
        assertTrue(blocks[0] is Markdown.Block.Heading)
        val paragraph = blocks[1] as Markdown.Block.Paragraph
        assertTrue(paragraph.text.any { it.bold && it.text == "bold" })
        assertTrue(paragraph.text.any { it.italic && it.text == "italic" })
        assertTrue(paragraph.text.any { it.code && it.text == "code" })
        assertTrue(paragraph.text.any { it.link == "https://a.example" && it.text == "link" })
        // Lines of one paragraph join up, as articles mustn't hard-wrap.
        assertTrue(paragraph.text.joinToString("") { it.text }.contains("text, with"))
        assertTrue(paragraph.text.last().text.endsWith("next line."))
        assertTrue(blocks[2] is Markdown.Block.Quote)
        assertEquals(1, (blocks[5] as Markdown.Block.Item).depth)
        assertEquals("1.", (blocks[6] as Markdown.Block.Item).marker)
        assertEquals("let x = 1", (blocks[7] as Markdown.Block.Code).text)
        assertEquals("https://a.example/p.png", (blocks[8] as Markdown.Block.Image).url)
        assertEquals(Markdown.Block.Rule, blocks[9])
    }

    @Test
    fun markdownKeepsSnakeCaseAndReadsNostrReferenceLinks() {
        val spans = Markdown.inline("snake_case_name stays and [ipsum][nostr:nevent1abc] links")
        assertTrue(spans.joinToString("") { it.text }.contains("snake_case_name"))
        assertTrue(spans.none { it.italic })
        assertEquals("nostr:nevent1abc", spans.first { it.link != null }.link)
        // HTML isn't allowed in articles: it stays visible text, never markup.
        assertEquals("<b>x</b>", Markdown.inline("<b>x</b>").joinToString("") { it.text })
    }

    // NIP-38

    @Test
    fun statusesClearWhenEmptyAndEndWhenExpired() {
        val general = event(Kind.STATUS, listOf(listOf("d", "general"), listOf("r", "https://nostr.world")), "Hiking")
        assertEquals(Status("Hiking", false, "https://nostr.world"), parseStatus(general))
        assertNull(parseStatus(event(Kind.STATUS, listOf(listOf("d", "general")), "")))
        val song = event(Kind.STATUS, listOf(listOf("d", "music"), listOf("expiration", "1700000100")), "Song")
        assertTrue(parseStatus(song, now = 1700000050)!!.music)
        assertNull(parseStatus(song, now = 1700000200))
    }

    // NIP-39

    @Test
    fun linkedAccountsParseAndPointAtTheirProofs() {
        val e = event(
            Kind.IDENTITIES,
            listOf(
                listOf("i", "github:semisol", "9721ce4ee4fceb91c9711ca2a6c9a5ab"),
                listOf("i", "mastodon:bitcoinhackers.org/@semisol", "109775066355589974"),
                listOf("i", "telegram:1087295469", "nostrdirectory/770"),
                listOf("i", "bad:name:extra"),
                listOf("i", "nocolon", "x"),
            ),
        )
        val list = parseIdentities(e)
        assertEquals(3, list.size)
        assertEquals("https://gist.github.com/semisol/9721ce4ee4fceb91c9711ca2a6c9a5ab", list[0].proofUrl)
        assertEquals("https://bitcoinhackers.org/@semisol/109775066355589974", list[1].proofUrl)
        assertEquals("https://t.me/nostrdirectory/770", list[2].proofUrl)
        assertEquals(listOf("i", "github:semisol", "9721ce4ee4fceb91c9711ca2a6c9a5ab"), list[0].tag())
    }

    @Test
    fun pastedGistAddressesBecomeIds() {
        assertEquals("9721ce4e", gistId("https://gist.github.com/semisol/9721ce4e"))
        assertEquals("9721ce4e", gistId(" gist.github.com/semisol/9721ce4e/ "))
        assertEquals("9721ce4e", gistId("https://gist.github.com/semisol/9721ce4e#file-proof-txt"))
        assertEquals("9721ce4e", gistId("9721ce4e"))
        val e = event(Kind.IDENTITIES, listOf(listOf("i", "github:semisol", "https://gist.github.com/semisol/9721ce4e")))
        assertEquals("9721ce4e", parseIdentities(e)[0].proof)
    }

    // NIP-46

    @Test
    fun bunkerLinksParse() {
        val remote = Keys.publicKey(Keys.generate())
        val b = RemoteSigner.parseBunker("bunker://$remote?relay=wss%3A%2F%2Frelay.nsec.app&relay=wss://nos.lol&secret=abc123")!!
        assertEquals(remote, b.remote)
        assertEquals(listOf("wss://relay.nsec.app", "wss://nos.lol"), b.relays)
        assertEquals("abc123", b.secret)
        assertNull(RemoteSigner.parseBunker("bunker://notakey?relay=wss://nos.lol"))
        assertNull(RemoteSigner.parseBunker("bunker://$remote"))
        assertNotNull(RemoteSigner.parseBunker("bunker://$remote?relay=wss://nos.lol"))
    }

    @Test
    fun nostrConnectLinksCarryWhatSignersNeed() {
        val client = Keys.publicKey(Keys.generate())
        val uri = RemoteSigner.nostrConnectUri(client, listOf("wss://relay.nsec.app"), "s3cret")
        assertTrue(uri.startsWith("nostrconnect://$client?"))
        assertTrue("relay=wss%3A%2F%2Frelay.nsec.app" in uri)
        assertTrue("secret=s3cret" in uri)
        assertTrue("name=Zino" in uri)
        assertTrue("perms=sign_event%2Cnip44_encrypt%2Cnip44_decrypt" in uri)
    }

    @Test
    fun feedsIncludeTheNewPostKinds() {
        listOf(Kind.PICTURE, Kind.VIDEO, Kind.SHORT_VIDEO, Kind.EDITABLE_VIDEO, Kind.EDITABLE_SHORT_VIDEO, Kind.ARTICLE).forEach {
            assertTrue("kind $it", it in Kind.POSTS)
        }
    }

    // NIP-14

    @Test
    fun repliesKeepTheSubject() {
        val note = event(Kind.NOTE, listOf(listOf("subject", " Lunch plans ")), "Where?")
        assertEquals("Lunch plans", subjectOf(note.tags))
        val (_, tags) = replyTags(note, "wss://r")
        assertEquals(listOf("subject", "Re: Lunch plans"), tags.first { it[0] == "subject" })
        // A reply to a reply doesn't stack "Re:".
        val reply = event(Kind.NOTE, tags, "Here")
        val (_, again) = replyTags(reply, "wss://r")
        assertEquals("Re: Lunch plans", again.first { it[0] == "subject" }[1])
        assertNull(subjectOf(event(Kind.NOTE, listOf(listOf("subject", "  "))).tags))
        assertTrue(replyTags(event(Kind.NOTE, emptyList()), "wss://r").second.none { it[0] == "subject" })
    }

    // NIP-84

    @Test
    fun highlightsNameTheirSource() {
        val author = Keys.publicKey(Keys.generate())
        val fromArticle = highlightOf(
            event(
                Kind.HIGHLIGHT,
                listOf(
                    listOf("e", "b".repeat(64)),
                    listOf("a", "30023:$author:essay", "wss://r.example"),
                    listOf("comment", "So true"),
                    listOf("context", "Before. The passage. After."),
                ),
                " The passage. ",
            ),
        )
        assertEquals("The passage.", fromArticle.text)
        assertEquals("So true", fromArticle.comment)
        assertEquals(Entity.Address("essay", author, 30023, listOf("wss://r.example")), fromArticle.source)

        val fromWeb = highlightOf(
            event(Kind.HIGHLIGHT, listOf(listOf("r", "https://other.example", "mention"), listOf("r", "https://site.example/post", "source")), "Words"),
        )
        assertNull(fromWeb.source)
        assertEquals("https://site.example/post", fromWeb.url)
        assertTrue(Kind.HIGHLIGHT in Kind.POSTS)
    }

    // NIP-A0

    @Test
    fun invoicesGoAtTheEndOfAPost() {
        val invoice = Invoice("lnbc1example", null, null, 0)
        assertEquals("Coffee fund\n\nlnbc1example", withInvoice("Coffee fund ", invoice))
        assertEquals("lnbc1example", withInvoice("", invoice))
        assertEquals("Coffee fund", withInvoice("Coffee fund", null))
    }

    @Test
    fun voiceMessagesReadTheirRecording() {
        val url = "https://blossom.example/abc.m4a"
        val tags = listOf(voiceImeta(url, "c".repeat(64), 1000, 12, listOf(0, 50, 100)))
        val voice = voiceOf(event(Kind.VOICE, tags, url))!!
        assertEquals(url, voice.url)
        assertEquals(12, voice.seconds)
        assertEquals(listOf(0, 50, 100), voice.waveform)
        assertNull(voiceOf(event(Kind.VOICE, emptyList(), "not a link")))
        // Under a note deep in a thread, a voice reply names the note that started it, so it's found with the rest.
        val rootId = "d".repeat(64)
        val author = Keys.publicKey(Keys.generate())
        val note = event(Kind.NOTE, listOf(listOf("e", rootId, "", "root", author), listOf("e", "e".repeat(64), "", "reply")))
        val underNote = threadRef(event(Kind.VOICE_REPLY, commentTags(note, "wss://r"), url))
        assertEquals(ThreadRef(rootId, note.id, author, note.pubkey), underNote)
        val top = event(Kind.NOTE, emptyList())
        assertEquals(ThreadRef(top.id, top.id, top.pubkey, top.pubkey), threadRef(event(Kind.VOICE_REPLY, commentTags(top, "wss://r"), url)))
        // Voice replies thread like comments (NIP-22).
        val (kind, replyTags) = replyTags(event(Kind.VOICE, tags, url), "wss://r")
        assertEquals(Kind.COMMENT, kind)
        val reply = event(Kind.VOICE_REPLY, replyTags, url)
        assertNotNull(threadRef(reply).root)
    }

    // NIP-66

    @Test
    fun monitorReportsAreSummed() {
        val other = LocalSigner(Keys.generate())
        val third = LocalSigner(Keys.generate())
        val url = "wss://relay.example"
        fun report(by: LocalSigner, at: Long, rtt: String, vararg extra: List<String>) =
            by.signNow(Draft(by.pubkey, at, RELAY_REPORT, listOf(listOf("d", "$url/"), listOf("rtt-open", rtt)) + extra, ""))
        val reports = listOf(
            report(signer, 1000, "900", listOf("R", "!payment"), listOf("N", "42")),
            // A newer report from the same monitor replaces its older one.
            report(signer, 2000, "100", listOf("R", "!payment"), listOf("N", "1")),
            report(other, 1500, "300", listOf("R", "payment")),
            report(third, 1800, "200", listOf("R", "!payment"), listOf("R", "auth")),
            // Too old to count.
            report(LocalSigner(Keys.generate()), 10, "5"),
        )
        val summary = summarizeReports(reports, since = 500)!!
        assertEquals(3, summary.monitors)
        assertEquals(2000L, summary.newest)
        assertEquals(200, summary.openMs)
        assertEquals(false, summary.payment)
        assertEquals(true, summary.auth)
        assertEquals(listOf(1), summary.nips)
        assertEquals(listOf(url, "$url/"), reportIds("$url/"))
        assertNull(summarizeReports(emptyList(), 0))
    }

    // NIP-51 sets

    @Test
    fun listsReadPublicAndPrivateEntries() {
        val alice = Keys.publicKey(Keys.generate())
        val bob = Keys.publicKey(Keys.generate())
        val set = event(Kind.FOLLOW_SET, listOf(listOf("d", "abc"), listOf("title", "Friends"), listOf("p", alice)))
        val list = parseList(set, private = listOf(listOf("p", bob), listOf("p", alice)))
        assertEquals("Friends", list.title)
        assertEquals(listOf(alice, bob), list.people)
        assertEquals("30000:abc", list.key)
        // No title: the older name tag, then the d tag.
        assertEquals("abc", parseList(event(Kind.FOLLOW_SET, listOf(listOf("d", "abc")))).title)
        val interests = parseList(event(Kind.INTERESTS, listOf(listOf("t", "#Nostr"), listOf("t", "art"))))
        assertEquals(listOf("nostr", "art"), interests.hashtags)

        val added = withEntry(set.tags, "p", bob, add = true)
        assertEquals(listOf("d", "abc"), added.first())
        assertEquals(listOf("p", bob), added.last())
        assertTrue(withEntry(added, "p", alice, add = false).none { it.size > 1 && it[1] == alice })
    }

    @Test
    fun listsKnowTheirPrivateEntriesAndKind() {
        val alice = Keys.publicKey(Keys.generate())
        val bob = Keys.publicKey(Keys.generate())
        val set = event(Kind.FOLLOW_SET, listOf(listOf("d", "abc"), listOf("p", alice)))
        // Only what's in the private part alone is out of reach.
        assertEquals(setOf(bob), parseList(set, private = listOf(listOf("p", bob), listOf("p", alice))).hidden)
        assertEquals(addressOf(set), parseList(set).address)
        // An empty list still knows what belongs in it.
        assertTrue(parseList(event(Kind.INTEREST_SET, listOf(listOf("d", "x")))).ofHashtags)
        assertTrue(!parseList(event(Kind.FOLLOW_SET, listOf(listOf("d", "x")))).ofHashtags)
    }

    @Test
    fun otherAppsNotesAreNotShownAsLists() {
        val alice = Keys.publicKey(Keys.generate())
        assertTrue(!parseList(event(Kind.FOLLOW_SET, listOf(listOf("d", "notifications/lastOpened")))).shown)
        assertTrue(!parseList(event(Kind.FOLLOW_SET, listOf(listOf("d", "mute"), listOf("p", alice)))).shown)
        // A list just started has a title and nobody in it; one from another app may have people and no title.
        assertTrue(parseList(event(Kind.FOLLOW_SET, listOf(listOf("d", "x"), listOf("title", "Friends")))).shown)
        assertTrue(parseList(event(Kind.FOLLOW_SET, listOf(listOf("d", "x"), listOf("p", alice)))).shown)
    }

    @Test
    fun listsAreRenamedAndSearched() {
        val tags = listOf(listOf("d", "x"), listOf("title", "Old"), listOf("t", "#Nostr"))
        assertEquals(listOf(listOf("d", "x"), listOf("title", "New"), listOf("t", "#Nostr")), withTitle(tags, "New"))
        assertEquals(listOf(listOf("d", "x"), listOf("title", "New")), withTitle(listOf(listOf("d", "x")), "New"))
        // A hashtag goes however it was written, and is never listed twice.
        assertTrue(withEntry(tags, "t", "nostr", add = false).none { it[0] == "t" })
        assertEquals(1, withEntry(tags, "t", "nostr", add = true).count { it[0] == "t" })
        val pack = parseList(event(Kind.FOLLOW_PACK, listOf(listOf("d", "x"), listOf("title", "Bitcoin Artists"), listOf("description", "Painters"))))
        assertTrue(pack.matches("artists bitcoin"))
        assertTrue(pack.matches("painter"))
        assertTrue(!pack.matches("bitcoin miners"))
    }

    // NIP-89

    @Test
    fun handlersAreRankedByRecommendations() {
        val appA = LocalSigner(Keys.generate())
        val appB = LocalSigner(Keys.generate())
        fun info(app: LocalSigner, d: String, name: String, vararg web: List<String>) =
            app.signNow(Draft(app.pubkey, 100, Kind.HANDLER_INFO, listOf(listOf("d", d), listOf("k", "30311")) + web, """{"name":"$name"}"""))
        val a = parseHandler(info(appA, "a", "Alpha", listOf("web", "https://alpha.example/e/<bech32>", "nevent")))!!
        val b = parseHandler(info(appB, "b", "Beta", listOf("web", "https://beta.example/<bech32>")))!!
        assertNull(parseHandler(info(appA, "c", "No web")))
        val pick = event(Kind.HANDLER_PICK, listOf(listOf("d", "30311"), listOf("a", b.address, "wss://r", "web")))
        assertEquals(listOf("Beta", "Alpha"), rankHandlers(listOf(a, b), listOf(pick)).map { it.name })

        val code = Nip19.naddr("live", appA.pubkey, 30311, listOf("wss://r.example"))
        assertEquals(Entity.Address("live", appA.pubkey, 30311, listOf("wss://r.example")), Nip19.decode(code))
        assertEquals("https://beta.example/$code", b.linkFor(code))
        // Alpha only opens nevent links.
        assertNull(a.linkFor(code))
        assertTrue(30311 !in Kind.DRAWN && Kind.NOTE in Kind.DRAWN)
    }

    @Test
    fun suggestedRelaysAreOpenAndWidelySeen() {
        val monitors = List(3) { LocalSigner(Keys.generate()) }
        fun report(by: LocalSigner, url: String, rtt: String, vararg extra: List<String>) =
            by.signNow(Draft(by.pubkey, 1000, RELAY_REPORT, listOf(listOf("d", url), listOf("rtt-open", rtt)) + extra, ""))
        val reports = monitors.flatMap { m ->
            listOf(
                report(m, "wss://fast.example/", "50"),
                report(m, "wss://slow.example", "900"),
                report(m, "wss://paid.example", "40", listOf("R", "payment")),
                report(m, "wss://mine.example", "30"),
            )
        } + report(monitors[0], "wss://lonely.example", "10")
        val picks = suggestRelays(reports, since = 500, exclude = setOf("wss://mine.example"), count = 5)
        assertEquals(listOf("wss://fast.example", "wss://slow.example"), picks)
    }

    @Test
    fun highlightsNameTheirSourceAndContext() {
        val article = event(Kind.ARTICLE, listOf(listOf("d", "essay")), "# Title\n\nFirst part. The **key** line here. Last part.\n\nAnother paragraph.")
        // Copied from the drawn article, without its Markdown.
        assertTrue(passageIn("the key line here", article.content))
        assertFalse(passageIn("not in it", article.content))
        val tags = highlightTags(article, "The key line here", "Agreed", "wss://r")
        assertEquals(listOf("a", addressOf(article), "wss://r"), tags[0])
        assertEquals(listOf("e", article.id, "wss://r"), tags[1])
        assertEquals(listOf("p", article.pubkey, "wss://r", "author"), tags[2])
        assertEquals("First part. The **key** line here. Last part.", tags.first { it[0] == "context" }[1])
        assertEquals("Agreed", tags.first { it[0] == "comment" }[1])
        // A passage that is its whole paragraph needs no context.
        assertNull(contextOf("Another paragraph.", article.content))
    }

    @Test
    fun sharedTextBecomesAPageHighlight() {
        // As Chrome shares a selection: the passage in quotes, then a link to it on the page.
        val shared = parseShared("\u201cThe key line here\u201d\nhttps://site.example/post#:~:text=The%20key%20line")
        assertEquals(SharedPassage("The key line here", "https://site.example/post"), shared)
        assertEquals(SharedPassage("Just words", null), parseShared("Just words"))
        assertEquals(SharedPassage("", "https://site.example/"), parseShared("https://site.example/"))
        assertEquals(listOf(listOf("r", "https://site.example/post", "source"), listOf("comment", "Yes")), pageHighlightTags("https://site.example/post", " Yes "))
    }

    @Test
    fun markdownLinksCloseTheirOwnBrackets() {
        val spans = Markdown.inline("[a] then [b](https://b.example/x_(y)) end")
        assertEquals("[a] then ", spans[0].text)
        assertEquals("b", spans[1].text)
        assertEquals("https://b.example/x_(y)", spans[1].link)
        assertEquals("pic", Markdown.inline("[![pic](https://a.example/p.png)](https://a.example)").single().text)
    }

    @Test
    fun picturesInArticlesAreAskedForOverHttps() {
        assertEquals("https://a.example/p.png", (Markdown.parse("![x](http://a.example/p.png)").single() as Markdown.Block.Image).url)
    }

    @Test(timeout = 20_000)
    fun veryLongParagraphsAreReadInGoodTime() {
        assertEquals(300_000, Markdown.inline("x".repeat(300_000)).single().text.length)
        assertEquals(100_000, Markdown.inline("[".repeat(100_000)).single().text.length)
        Markdown.parse("# a" + " ".repeat(200_000) + "b")
    }

    @Test
    fun changingALinkedAccountKeepsTheRest() {
        val tags = listOf(listOf("i", "github:Ann", "1"), listOf("i", "mastodon:m.example/@ann", "2"), listOf("x", "kept"))
        val github = Identity("github", "ann", "3")
        // Adding one that's there already replaces its proof.
        assertEquals(tags.drop(1) + listOf(github.tag()), withIdentities(tags, listOf(github), emptyList()))
        assertEquals(tags.drop(1), withIdentities(tags, emptyList(), listOf(Identity("github", "Ann", "1"))))
    }

    @Test
    fun aFilterKnowsWhatItAskedFor() {
        val e = Event("a".repeat(64), "b".repeat(64), 100, Kind.NOTE, listOf(listOf("t", "Art"), listOf("p", "c".repeat(64))), "", "")
        assertTrue(Filter().matches(e))
        assertTrue(Filter(ids = listOf(e.id), authors = listOf(e.pubkey), kinds = listOf(Kind.NOTE)).matches(e))
        assertTrue(Filter(tags = mapOf("t" to listOf("art"))).matches(e))
        assertTrue(Filter(tags = mapOf("d" to listOf(""))).matches(e))
        assertFalse(Filter(authors = listOf("d".repeat(64))).matches(e))
        assertFalse(Filter(kinds = listOf(Kind.METADATA)).matches(e))
        assertFalse(Filter(tags = mapOf("p" to listOf("d".repeat(64)))).matches(e))
    }

    @Test
    fun aContentWarningMarksAPostSensitive() {
        val post = { tags: Tags -> Event("a".repeat(64), "b".repeat(64), 100, Kind.NOTE, tags, "text", "") }
        // The reason is optional.
        assertTrue(isSensitive(post(listOf(listOf("content-warning")))))
        assertTrue(isSensitive(post(listOf(listOf("content-warning", "NSFW")))))
        assertFalse(isSensitive(post(listOf(listOf("t", "content-warning")))))
    }
}
