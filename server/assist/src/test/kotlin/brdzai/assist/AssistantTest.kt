package brdzai.assist

import brdzai.core.Catalog
import brdzai.core.CatalogEditor
import brdzai.core.CatalogDocs
import brdzai.core.Database
import brdzai.db.tables.references.EXTERNAL_ID
import brdzai.db.tables.references.HOLDING
import brdzai.db.tables.references.ITEM_LIST
import brdzai.db.tables.references.LIST_ITEM
import brdzai.db.tables.references.MEDIA_FILE
import brdzai.db.tables.references.WORK
import brdzai.search.LuceneSearchIndex
import brdzai.sources.Candidate
import brdzai.sources.OnlineCollection
import brdzai.sources.OnlineSource
import brdzai.wire.CardPart
import brdzai.wire.ChoicesPart
import brdzai.wire.TextPart
import org.h2.jdbcx.JdbcDataSource
import org.jooq.DSLContext
import org.jooq.SQLDialect
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AssistantTest {
    private lateinit var dsl: DSLContext
    private val index = LuceneSearchIndex.inMemory()
    private lateinit var assistant: Assistant
    private val ids = mutableMapOf<String, Long>()

    @BeforeTest fun setUp() {
        val ds = JdbcDataSource().apply { setURL("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1") }
        Database.migrate(ds)
        dsl = Database.dsl(ds, SQLDialect.H2)
        work("beast", "movie", "The Beast", 2023, imdb = "tt14948432", nasFile = true)
        work("dune84", "movie", "Dune", 1984)
        work("dune21", "movie", "Dune", 2021, list = "vids-wishlist")
        work("dunebook", "book", "Dune", 1965)
        index.rebuild(CatalogDocs.all(dsl))
        assistant = Assistant(index, Catalog(dsl))
    }

    @AfterTest fun tearDown() = index.close()

    private fun work(key: String, kind: String, title: String, year: Int?, imdb: String? = null, nasFile: Boolean = false, list: String? = null) {
        val id = dsl.insertInto(WORK, WORK.KIND, WORK.TITLE, WORK.NORM_TITLE, WORK.RELEASE_YEAR)
            .values(kind, title, brdzai.core.Titles.normalize(title), year).returningResult(WORK.ID).fetchOne()!!.value1()!!
        ids[key] = id
        imdb?.let { dsl.insertInto(EXTERNAL_ID, EXTERNAL_ID.SOURCE, EXTERNAL_ID.ID_VALUE, EXTERNAL_ID.WORK_ID).values("imdb", it, id).execute() }
        if (nasFile) {
            val h = dsl.insertInto(HOLDING, HOLDING.WORK_ID, HOLDING.SOURCE, HOLDING.LABEL).values(id, "nas", "movies")
                .returningResult(HOLDING.ID).fetchOne()!!.value1()!!
            dsl.insertInto(MEDIA_FILE, MEDIA_FILE.HOLDING_ID, MEDIA_FILE.REL_PATH, MEDIA_FILE.SIZE_BYTES, MEDIA_FILE.DURATION_S,
                MEDIA_FILE.HEIGHT, MEDIA_FILE.CODEC, MEDIA_FILE.SUBTITLES)
                .values(h, "Movies/The Beast (2023)/beast.mkv", 3L shl 30, 8760, 1080, "hevc", "eng,fra").execute()
        }
        list?.let { slug ->
            val listId = dsl.select(ITEM_LIST.ID).from(ITEM_LIST).where(ITEM_LIST.SLUG.eq(slug)).fetchOne(ITEM_LIST.ID)!!
            dsl.insertInto(LIST_ITEM, LIST_ITEM.LIST_ID, LIST_ITEM.WORK_ID, LIST_ITEM.ORIGIN).values(listId, id, "manual").execute()
        }
    }

    @Test fun `clear winner gets a full card`() {
        val parts = assistant.reply("the beast 2023")
        val card = assertIs<CardPart>(parts.first())
        assertEquals("The Beast", card.title)
        assertEquals("2h 26m · 1080p · hevc · 3.0 GB · subs: eng fra", card.facts["Files"])
        assertEquals(listOf("You have it: NAS (movies)"), card.notes)
        assertEquals("https://www.imdb.com/title/tt14948432/", card.actions.single().url)
    }

    @Test fun `ambiguous gives choices, and choosing shows the card`() {
        val choices = assertIs<ChoicesPart>(assistant.reply("dune").single())
        assertEquals(3, choices.options.size)
        val pick = choices.options.first { it.year == 2021 }
        val shown = assistant.act(pick.actions.single().id)
        assertTrue(shown.ok)
        assertEquals(listOf("On your Vids wish list"), (shown.parts.single() as CardPart).notes)
    }

    @Test fun `kind hint narrows`() {
        val card = assertIs<CardPart>(assistant.reply("book dune").first())
        assertEquals("book", card.kind)
    }

    @Test fun `lookup by id`() {
        assertEquals("The Beast", (assistant.reply("tt14948432").single() as CardPart).title)
        assertIs<TextPart>(assistant.reply("tt0000001").single())
    }

    @Test fun `no match says so`() {
        assertEquals("Nothing matches “zzqx”.", (assistant.reply("zzqx").single() as TextPart).text)
    }

    @Test fun `unknown action`() = assertEquals(false, assistant.act("nope").ok)

    // --- online sources

    private val alien = Candidate("fake:movie:348", "movie", "Alien", 1979, imageUrl = "https://image.tmdb.org/t/p/w500/a.jpg",
        summary = "In space no one can hear you scream.", webUrl = "https://tmdb/348", sourceName = "Fake")
    private val beastOnline = Candidate("fake:movie:1", "movie", "The Beast", 2023, sourceName = "Fake")
    private val beast1946 = Candidate("fake:movie:2", "movie", "The Beast", 1946, sourceName = "Fake")
    private val duneOnline = Candidate("fake:movie:3", "movie", "Dune: Part Two", 2024, sourceName = "Fake")

    private inner class Fake(val results: List<Candidate>, val full: Map<String, Candidate> = emptyMap(),
                             val coll: OnlineCollection? = null) : OnlineSource {
        override fun collection(name: String) = coll?.takeIf { name.equals("beasts", ignoreCase = true) }
        override val prefix = "fake"
        override val kinds = setOf("movie", "series")
        var searches = 0
        override fun search(text: String, limit: Int) = results.also { searches++ }.take(limit)
        override fun details(id: String) = full[id]
        override fun lookup(source: String, value: String) = if (value == "tt0078748") alien else null
    }

    private fun with(vararg results: Candidate, full: Map<String, Candidate> = emptyMap()) =
        Fake(results.toList(), full).let { it to Assistant(index, Catalog(dsl), listOf(it)) }

    @Test fun `nothing in catalog, one online match gets a card`() {
        val (_, a) = with(alien)
        val parts = a.reply("alien")
        assertEquals("Not in your catalog.", (parts[0] as TextPart).text)
        val card = parts[1] as CardPart
        assertEquals("fake:movie:348", card.workId)
        assertEquals("https://image.tmdb.org/t/p/w500/a.jpg", card.imageUrl)
        assertEquals("In space no one can hear you scream.", card.summary)
        assertEquals(listOf("Not in your catalog · from Fake"), card.notes)
        assertEquals("https://tmdb/348", card.actions.single().url)
    }

    @Test fun `exact catalog match hides online extras`() {
        val (_, a) = with(beastOnline, beast1946)
        assertEquals(1, a.reply("the beast 2023").size) // the catalog card only
    }

    @Test fun `a different typed year shows online extras, minus the catalog duplicate`() {
        val (_, a) = with(beastOnline, beast1946)
        val parts = a.reply("the beast 1946")
        assertEquals("The Beast", (parts[0] as CardPart).title)
        val online = parts.last() as ChoicesPart
        assertEquals("Not in your catalog:", online.prompt)
        assertEquals(listOf(1946), online.options.map { it.year })
    }

    @Test fun `online result in the catalog by title and year is not offered, even if not a search hit`() {
        val (_, a) = with(Candidate("fake:movie:9", "movie", "Dune", 2021, sourceName = "Fake"), duneOnline)
        val parts = a.reply("dune part two")
        assertEquals("Not in your catalog.", (parts[0] as TextPart).text)
        assertEquals("Dune: Part Two", (parts[1] as CardPart).title)
    }

    @Test fun `showing an online choice, and details revealing it is in the catalog`() {
        val inCatalog = alien.copy(id = "fake:movie:7", title = "Beast, The (renamed)", imdbId = "tt14948432")
        val (_, a) = with(alien, full = mapOf("fake:movie:7" to inCatalog))
        val shown = a.act("show:fake:movie:348") // not seen yet, and details() unknown
        assertEquals(false, shown.ok)
        a.reply("alien") // now remembered from the search
        assertEquals("Alien", (a.act("show:fake:movie:348").parts.single() as CardPart).title)
        assertEquals("The Beast", (a.act("show:fake:movie:7").parts.single() as CardPart).title)
    }

    @Test fun `lookup falls back to online`() {
        val (_, a) = with()
        val parts = a.reply("tt0078748")
        assertEquals("Alien", (parts[1] as CardPart).title)
    }

    @Test fun `kind hint skips sources that can't help`() {
        val (fake, a) = with(alien)
        a.reply("book alien")
        assertEquals(0, fake.searches)
    }

    @Test fun `a failing source doesn't break the reply`() {
        val broken = object : OnlineSource {
            override val prefix = "x"; override val kinds = setOf("movie")
            override fun search(text: String, limit: Int): List<Candidate> = error("boom")
            override fun details(id: String): Candidate? = null
        }
        val card = Assistant(index, Catalog(dsl), listOf(broken)).reply("the beast 2023").single() as CardPart
        assertEquals("The Beast", card.title)
    }

    // --- wish lists

    private fun editing(vararg online: OnlineSource) = Assistant(index, Catalog(dsl), online.toList(),
        editor = CatalogEditor(dsl), reindex = { id -> index.upsert(CatalogDocs.forIds(dsl, listOf(id))) })

    @Test fun `catalog item not held gets add, and adding puts it on the vids wish list`() {
        val a = editing()
        val card = a.act("show:${ids["dune84"]}").parts.single() as CardPart
        val add = card.actions.first()
        assertEquals("Add to Vids wish list" to true, add.label to add.isDefault)
        val r = a.act(add.id)
        assertEquals("Added to your Vids wish list.", (r.parts[0] as TextPart).text)
        val after = r.parts[1] as CardPart
        assertEquals(listOf("On your Vids wish list"), after.notes)
        assertTrue(after.actions.none { it.label.startsWith("Add") })
        assertEquals(listOf(ids["dune84"].toString(), ids["dune21"].toString()).sorted(),
            index.search(brdzai.search.SearchQuery("dune", onList = "vids-wishlist")).hits.map { it.id }.sorted())
        assertEquals("Already on your Vids wish list.", (a.act(add.id).parts[0] as TextPart).text)
    }

    @Test fun `held items and items already on their list get no add`() {
        val a = editing()
        assertTrue((a.reply("the beast 2023").first() as CardPart).actions.none { it.label.startsWith("Add") })
        assertTrue((a.act("show:${ids["dune21"]}").parts.single() as CardPart).actions.none { it.label.startsWith("Add") })
    }

    @Test fun `books go on the book wish list`() {
        val card = editing().act("show:${ids["dunebook"]}").parts.single() as CardPart
        assertEquals("Add to Book wish list", card.actions.first().label)
    }

    @Test fun `adding an online result creates it in the catalog with its ids`() {
        val chamber = Candidate("fake:movie:410", "movie", "Infinity Chamber", 2016, imageUrl = "https://image.tmdb.org/t/p/w500/i.jpg",
            sourceName = "Fake")
        val full = chamber.copy(imdbId = "tt5091612")
        val fake = Fake(listOf(chamber), mapOf("fake:movie:410" to full))
        val a = editing(fake)
        val card = a.reply("infinity chamber").last() as CardPart
        val add = card.actions.first()
        assertEquals("add:vids-wishlist:fake:movie:410", add.id)
        val r = a.act(add.id)
        assertEquals("Added to your Vids wish list.", (r.parts[0] as TextPart).text)
        val created = r.parts[1] as CardPart
        assertEquals(listOf("Infinity Chamber", "2016"), listOf(created.title, created.year.toString()))
        assertEquals("https://image.tmdb.org/t/p/w500/i.jpg", created.imageUrl)
        assertEquals(created.workId.toLong(), Catalog(dsl).findByExternalId("imdb", "tt5091612"))
        // Now it's in the catalog: searching finds it there, on the list, and the same online hit isn't offered again.
        val again = a.reply("infinity chamber")
        assertEquals(listOf("On your Vids wish list"), (again.single() as CardPart).notes)
        // Adding the same online item again doesn't duplicate the work.
        a.act(add.id)
        assertEquals(1, dsl.fetchCount(WORK, WORK.TITLE.eq("Infinity Chamber")))
    }

    // --- the vids wish list kept elsewhere (morsor)

    /** In-memory stand-in for a remote wish list. */
    private class FakeRemote(vararg listed: String, var fail: Boolean = false) : brdzai.sources.RemoteWishlist {
        val entries = listed.toMutableList()
        override val available = true
        override fun contains(title: String, year: Int?) = entries.any { brdzai.sources.RemoteWishlist.matches(it, title, year) }
        override fun add(title: String, year: Int?) = when {
            fail -> brdzai.sources.RemoteWishlist.Added.FAILED
            contains(title, year) -> brdzai.sources.RemoteWishlist.Added.ALREADY
            else -> { entries += brdzai.sources.RemoteWishlist.text(title, year); brdzai.sources.RemoteWishlist.Added.ADDED }
        }
    }

    private fun remote(r: brdzai.sources.RemoteWishlist, vararg online: OnlineSource) = Assistant(index, Catalog(dsl), online.toList(),
        editor = CatalogEditor(dsl), reindex = { id -> index.upsert(CatalogDocs.forIds(dsl, listOf(id))) },
        remoteLists = mapOf(Assistant.VIDS_WISHLIST to r))

    @Test fun `a demo offers adds but refuses them, storing nothing anywhere`() {
        val r = FakeRemote()
        val a = Assistant(index, Catalog(dsl), editor = CatalogEditor(dsl),
            remoteLists = mapOf(Assistant.VIDS_WISHLIST to r), refusal = "Not available in the demo, sorry!")
        val add = (a.act("show:${ids["dune84"]}").parts.single() as CardPart).actions.first()
        assertEquals("Add to Vids wish list", add.label)
        val res = a.act(add.id)
        assertEquals(false, res.ok)
        assertEquals("Not available in the demo, sorry!", (res.parts.single() as TextPart).text)
        assertEquals(emptyList(), r.entries)
        assertEquals(false, a.act("new:${Assistant.VIDS_WISHLIST}:movie", "Alien (1979)").ok)
    }

    @Test fun `vids adds go to the remote list as Title (Year), nothing stored here`() {
        val r = FakeRemote()
        val a = remote(r)
        val add = (a.act("show:${ids["dune84"]}").parts.single() as CardPart).actions.first()
        assertEquals("Add to Vids wish list", add.label)
        val res = a.act(add.id)
        assertEquals("Added to your Vids wish list.", (res.parts[0] as TextPart).text)
        assertEquals(listOf("Dune (1984)"), r.entries)
        val after = res.parts[1] as CardPart
        assertEquals(listOf("On your Vids wish list"), after.notes)
        assertTrue(after.actions.none { it.label.startsWith("Add") })
        assertEquals(1, dsl.fetchCount(LIST_ITEM)) // only the fixture's own row
        assertEquals("Already on your Vids wish list.", (a.act(add.id).parts[0] as TextPart).text)
    }

    @Test fun `the remote list, not imported rows, says what is on it`() {
        val a = remote(FakeRemote("Dune (1984)"))
        // dune21 has an imported vids-wishlist row here but isn't on the remote list.
        val d21 = a.act("show:${ids["dune21"]}").parts.single() as CardPart
        assertEquals(emptyList(), d21.notes)
        assertEquals("Add to Vids wish list", d21.actions.first().label)
        val d84 = a.act("show:${ids["dune84"]}").parts.single() as CardPart
        assertEquals(listOf("On your Vids wish list"), d84.notes)
        assertTrue(d84.actions.none { it.label.startsWith("Add") })
        // Books stay on the local list.
        assertEquals("Add to Book wish list", (a.act("show:${ids["dunebook"]}").parts.single() as CardPart).actions.first().label)
    }

    @Test fun `online results and typed titles go to the remote list too`() {
        val r = FakeRemote()
        val chamber = Candidate("fake:movie:410", "movie", "Infinity Chamber", 2016, sourceName = "Fake")
        val a = remote(r, Fake(listOf(chamber)))
        val card = a.reply("infinity chamber").last() as CardPart
        val res = a.act(card.actions.first().id)
        assertEquals("Added to your Vids wish list.", (res.parts[0] as TextPart).text)
        assertEquals(listOf("Infinity Chamber (2016)"), r.entries)
        assertEquals(0, dsl.fetchCount(WORK, WORK.TITLE.eq("Infinity Chamber"))) // not created here
        assertEquals(listOf("Not in your catalog · from Fake", "On your Vids wish list"), (res.parts[1] as CardPart).notes)

        val typed = a.act("new:vids-wishlist:movie", "The Zorp Returns (2024)")
        assertEquals("Added to your Vids wish list.", (typed.parts[0] as TextPart).text)
        assertEquals("Infinity Chamber (2016)|The Zorp Returns (2024)", r.entries.joinToString("|"))
        assertEquals(0, dsl.fetchCount(WORK, WORK.TITLE.eq("The Zorp Returns")))
    }

    @Test fun `remote failure is reported, unavailable remote offers no add`() {
        val failing = remote(FakeRemote(fail = true))
        val add = (failing.act("show:${ids["dune84"]}").parts.single() as CardPart).actions.first()
        val res = failing.act(add.id)
        assertEquals(false, res.ok)
        assertEquals("Couldn't add it to your Vids wish list right now; try again.", (res.parts.single() as TextPart).text)
        val off = remote(brdzai.sources.RemoteWishlist.Unavailable)
        assertTrue((off.act("show:${ids["dune84"]}").parts.single() as CardPart).actions.none { it.label.startsWith("Add") })
        assertEquals(false, off.act("add:vids-wishlist:${ids["dune84"]}").ok)
    }

    @Test fun `no exact title and year offers adding it as typed, editable`() {
        val near = Candidate("fake:movie:7", "movie", "The Zorp", 1999, sourceName = "Fake")
        val a = editing(Fake(listOf(near)))
        val typed = a.reply("the zorp 2024").last() as CardPart
        assertEquals("The Zorp" to 2024, typed.title to typed.year)
        assertEquals(listOf("new:vids-wishlist:movie", "new:book-wishlist:book"), typed.actions.map { it.id })
        assertEquals("The Zorp (2024)", typed.actions.first().input)
        // The user edits the text before it's added.
        val r = a.act(typed.actions.first().id, "The Zorp Returns (2024)")
        assertEquals("Added to your Vids wish list.", (r.parts[0] as TextPart).text)
        val created = r.parts[1] as CardPart
        assertEquals(listOf("The Zorp Returns", "2024", "movie"), listOf(created.title, created.year.toString(), created.kind))
        assertEquals(listOf("On your Vids wish list"), created.notes)
        // Again: same work, not a second one.
        assertEquals("Already on your Vids wish list.", (a.act(typed.actions.first().id, "the zorp returns (2024)").parts[0] as TextPart).text)
        assertEquals(1, dsl.fetchCount(WORK, WORK.TITLE.eq("The Zorp Returns")))
    }

    @Test fun `a typed year is left out of online queries and puts that year first`() {
        val asked = mutableListOf<Pair<String, Int>>()
        val older = Candidate("fake:movie:20", "movie", "Black Box", 2005, sourceName = "Fake")
        val wanted = Candidate("fake:movie:21", "movie", "Black Box", 2020, sourceName = "Fake")
        val src = object : OnlineSource by Fake(emptyList()) {
            override fun search(text: String, limit: Int) = listOf(older, wanted).also { asked += text to limit }.take(limit)
        }
        val parts = Assistant(index, Catalog(dsl), listOf(src)).reply("Black Box (2020)")
        assertEquals("Black Box", asked.single().first)
        assertTrue(asked.single().second > Assistant.MAX_ONLINE)
        assertEquals(2020, (parts.first { it is ChoicesPart } as ChoicesPart).options.first().year)
    }

    @Test fun `spacing between letters and digits doesn't matter`() {
        work("ikarie", "movie", "Ikarie XB 1", 1964)
        index.rebuild(CatalogDocs.all(dsl))
        val a = editing(Fake(listOf(Candidate("fake:movie:30", "movie", "Ikarie XB 1", 1964, sourceName = "Fake"))))
        val parts = a.reply("ikarie xb1")
        assertEquals("Ikarie XB 1", (parts.first() as CardPart).title)
        assertTrue(parts.none { it is ChoicesPart || (it is CardPart && it.workId == "typed") }, parts.toString())
    }

    @Test fun `split typed year`() {
        assertEquals("Black Box" to 2020, Assistant.splitTyped("Black Box (2020)"))
        assertEquals("the zorp" to 2024, Assistant.splitTyped("the zorp 2024"))
        assertEquals("2001: a space odyssey" to null, Assistant.splitTyped("2001: a space odyssey"))
        assertEquals("1917" to null, Assistant.splitTyped("1917"))
    }

    @Test fun `a hint picks the list, and an exact match anywhere offers nothing as typed`() {
        val a = editing(Fake(listOf(Candidate("fake:movie:8", "movie", "The Zorp", 1999, sourceName = "Fake"))))
        assertEquals(listOf("new:book-wishlist:book"), (a.reply("book zorp").last() as CardPart).actions.map { it.id })
        assertTrue(a.reply("the zorp 1999").none { it is CardPart && it.workId == "typed" })
        assertTrue(a.reply("dune 1984").none { it is CardPart && it.workId == "typed" })
        assertTrue(assistant.reply("zzqx").none { it is CardPart }) // read-only: no add
        assertEquals(false, a.act("new:vids-wishlist:book", "Zorp").ok)
        assertEquals(false, a.act("new:vids-wishlist:movie", "  ").ok)
    }

    @Test fun `unknown list or read-only assistant`() {
        assertEquals(false, editing().act("add:nope:${ids["dune84"]}").ok)
        assertEquals(false, assistant.act("add:vids-wishlist:${ids["dune84"]}").ok)
    }

    @Test fun `collection lists every title, marked, in order`() {
        val coll = OnlineCollection("Beasts Collection", listOf(
            Candidate("fake:movie:1", "movie", "The Beast", 2023, sourceName = "Fake"), // held
            Candidate("fake:movie:2", "movie", "Dune", 2021, sourceName = "Fake"),       // on the vids wish list
            Candidate("fake:movie:3", "movie", "Beast II", 2027, sourceName = "Fake"),   // not in catalog
        ))
        val a = Assistant(index, Catalog(dsl), listOf(Fake(emptyList(), coll = coll)))
        val parts = a.reply("the beasts movies")
        assertEquals("Beasts Collection: 3 titles, you have 1, 1 more on your lists.", (parts[0] as TextPart).text)
        val opts = (parts[1] as ChoicesPart).options
        assertEquals(listOf("The Beast", "Dune", "Beast II"), opts.map { it.title })
        assertEquals(listOf("You have it: NAS (movies)"), opts[0].notes)
        assertEquals(listOf("On your Vids wish list"), opts[1].notes)
        assertEquals(listOf("Not in your catalog"), opts[2].notes)
        assertEquals("Beast II", (a.act(opts[2].actions.single().id).parts.single() as CardPart).title)
    }

    @Test fun `no such collection falls back to a plain search`() {
        val a = Assistant(index, Catalog(dsl), listOf(Fake(emptyList())))
        assertEquals("Nothing matches “the zzqx movies”.", (a.reply("the zzqx movies").single() as TextPart).text)
    }

    @Test fun `collection titles match prefixed folder names, preferring exact and held`() {
        work("gf", "movie", "James Bond 007 - Goldfinger", 1964, nasFile = true)
        work("gfOther", "movie", "Goldfinger Revisited", 1999) // different year: no match
        work("it", "movie", "Not It", 2017, nasFile = true)  // short titles must be exact
        val coll = OnlineCollection("Beasts Collection", listOf(
            Candidate("fake:movie:1", "movie", "Goldfinger", 1964, sourceName = "Fake"),
            Candidate("fake:movie:2", "movie", "It", 2017, sourceName = "Fake"),
        ))
        val parts = Assistant(index, Catalog(dsl), listOf(Fake(emptyList(), coll = coll))).reply("the beasts movies")
        val opts = (parts[1] as ChoicesPart).options
        assertEquals("James Bond 007 - Goldfinger", opts[0].title)
        assertEquals(listOf("Not in your catalog"), opts[1].notes)
    }

    @Test fun `held files get play and download, which return media links`() {
        val a = Assistant(index, Catalog(dsl), mediaUrl = { id, dl -> "/media/$id" + (if (dl) "/download" else "") + "?sig=x" })
        val card = a.reply("the beast 2023").first() as CardPart
        assertEquals(listOf("Play", "Download", "IMDb"), card.actions.map { it.label })
        assertTrue(card.actions[0].isDefault)
        val media = a.act(card.actions[0].id).parts.single() as brdzai.wire.MediaPart
        assertEquals("The Beast", media.title)
        assertTrue(media.streamUrl.matches(Regex("/media/\\d+\\?sig=x")), media.streamUrl)
        assertTrue(media.downloadUrl.contains("/download?"))
        assertEquals(3L shl 30, media.sizeBytes)
        // Without a media root there are no such actions.
        assertTrue((assistant.reply("the beast 2023").first() as CardPart).actions.none { it.label == "Play" })
    }
}
