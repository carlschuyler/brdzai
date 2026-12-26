package brdzai.importer

import brdzai.core.Kinds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadersTest {
    @Test fun `nas videos with files, titles-only troves`() {
        val r = NasReader.read(Fixtures.troves)
        val dollars = r.records.first { it.title == "\$ (Dollars)" }
        assertEquals(1971, dollars.year)
        val f = dollars.holding!!.files.single()
        assertEquals("video/Movies/\$ (Dollars) (1971)/Dollars.1971.1080p.WEBRip.x265-RARBG.mp4", f.relPath)
        assertEquals(listOf(7246, 1920, 1080), listOf(f.durationS, f.width, f.height))
        assertEquals(listOf("eng", "spa"), f.subtitles)
        val wire = r.records.first { it.title == "The Wire" }
        assertEquals(Kinds.SERIES, wire.kind); assertNull(wire.year); assertTrue(wire.holding!!.files.isEmpty())
        assertEquals(3 + 2, r.records.size)
        assertTrue(r.skipped.any { it == "nas-other-videos: missing" })
    }

    @Test fun `nas mapping is read from tab-separated lines`() {
        val m = NasReader.loadMapping("# comment\n\nmy-movies\tmovies\tmovie\tMedia/Movies\n")
        assertEquals(listOf(NasReader.Category("my-movies", "movies", Kinds.MOVIE, "Media/Movies")), m)
        assertFailsWith<IllegalArgumentException> { NasReader.loadMapping("my-movies\tmovies\tmovie\n") }
    }

    @Test fun `over-escaped non-ascii is decoded`() {
        val bs = "\\".repeat(64)
        assertEquals("8 ½ (1963)/8½.mp4", NasReader.unescape("8 ${bs}u00bd (1963)/8${bs}u00bd.mp4"))
        assertEquals("plain/path.mp4", NasReader.unescape("plain/path.mp4"))
    }

    @Test fun `imdb troves, watchlist, unsupported types skipped`() {
        val r = ImdbReader.read(Fixtures.troves)
        assertEquals(4, r.records.size) // not zbigniew-imdb-titles: it isn't an imdb- trove
        val butcher = r.records.first { it.externalIds["imdb"] == "tt0064106" }
        assertEquals("Le boucher", butcher.originalTitle)
        assertEquals(1970, butcher.year)
        assertEquals(ImdbReader.WATCHLIST_SLUG, butcher.list!!.slug)
        assertEquals(2014, butcher.list!!.addedAt!!.year)
        assertEquals(Kinds.SERIES, r.records.first { it.title == "The Wire" }.kind)
        assertNull(r.records.first { it.title == "A Hard Day's Night" }.list)
        assertNull(r.records.first { it.title == "Amélie" }.list)
        assertEquals(listOf("imdb-watchlist: Some Podcast (Podcast Series)"), r.skipped)
    }

    @Test fun `amazon video troves only, titles cleaned, on the amazon video wish list`() {
        val r = AmazonReader.read(Fixtures.troves, AmazonReader.defaultMapping())
        assertEquals(listOf("Kings: The Complete Series", "Studio 54", "The Butcher", "Three's Company - The Complete Series + Bonus Content"),
            r.records.map { it.title }.sorted())
        assertTrue(r.records.all { it.list!!.slug == AmazonReader.LIST && it.kind == Kinds.MOVIE })
        val s54 = r.records.first { it.title == "Studio 54" }
        assertEquals(1998, s54.year)
        assertEquals("https://m.media-amazon.com/images/I/516LqR9cPFL.jpg", s54.image!!.url)
        assertEquals("B00EDMFYD4", s54.externalIds["asin"])
        assertEquals(2026, s54.list!!.addedAt!!.year) // "February 28, 2026"
        assertEquals(1, r.records.first { it.title == "The Butcher" }.list!!.addedAt!!.monthValue) // "2026-01-12"
        assertTrue(r.skipped.any { it == "amazon-Movies on Disc #3: no title" })
        assertTrue(r.skipped.none { it.startsWith("amazon-Shaving") }) // not mapped: never read
    }

    @Test fun `mixed list keeps its videos, skips books and unknowns`() {
        val r = AmazonReader.read(Fixtures.troves, AmazonReader.defaultMapping())
        val unfiled = r.skipped.filter { it.startsWith("amazon-Unsorted") }
        assertEquals(3, unfiled.size)
        assertTrue(unfiled.any { it.contains("book, not imported: The Sparrow") })
        assertTrue(unfiled.any { it.contains("book, not imported: The God Equation") })
        assertTrue(unfiled.any { it.contains("can't tell") && it.contains("Asimov") })
    }

    @Test fun `trove ids are path-encoded`() {
        assertEquals("amazon-Movies%20on%20Disc", MorsorTroves.encode("amazon-Movies on Disc"))
    }

    @Test fun `demo troves - owned films with where they are, and the demo watchlist`() {
        val docs = mapOf(
            "demo-dvds" to """{"id":"demo-dvds","items":[{"video":{"title":"Cinema Paradiso (1988)","year":"1988",
                "imdbId":"tt0095765","subtitles":["ita","eng"],"location":"Shelf A1"}}]}""",
            "demo-streaming" to """{"id":"demo-streaming","items":[{"video":{"title":"Roma (2018)","location":"Apple TV"}}]}""",
            "imdb-demo-watchlist" to """{"id":"imdb-demo-watchlist","items":[{"movie":{"title":"La Strada",
                "imdbId":"tt0047528","titleType":"Movie","year":"1954","created":"2025-01-02"}}]}""",
        ).mapValues { kotlinx.serialization.json.Json.parseToJsonElement(it.value) as kotlinx.serialization.json.JsonObject }
        val troves = object : Troves {
            override fun ids() = docs.keys.toList()
            override fun get(id: String) = docs[id]
        }
        val r = DemoReader.read(troves)
        val paradiso = r.records.first { it.title == "Cinema Paradiso" }
        assertEquals(1988, paradiso.year)
        assertEquals(mapOf("imdb" to "tt0095765"), paradiso.externalIds)
        assertEquals(HoldingRec("DVD", "Shelf A1"), paradiso.holding)
        assertEquals(HoldingRec("Streaming", "Apple TV"), r.records.first { it.title == "Roma" }.holding)
        assertTrue(r.skipped.any { it == "demo-blurays: missing" })
        val strada = ImdbReader.read(troves, DemoReader.WATCHLIST_TROVE).records.single()
        assertEquals(ImdbReader.WATCHLIST_SLUG, strada.list!!.slug)
    }
}
