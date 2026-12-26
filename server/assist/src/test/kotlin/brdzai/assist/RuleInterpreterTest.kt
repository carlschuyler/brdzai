package brdzai.assist

import brdzai.core.Kinds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RuleInterpreterTest {
    private fun i(s: String) = RuleInterpreter.interpret(s)

    @Test fun `imdb id and url`() {
        assertEquals(Intent.Lookup("imdb", "tt0064106"), i("tt0064106"))
        assertEquals(Intent.Lookup("imdb", "tt0064106"), i("https://www.imdb.com/title/tt0064106/?ref_=x"))
    }

    @Test fun `isbn 10 and 13, dashes, bad checksum`() {
        assertEquals(Intent.Lookup("isbn13", "9780441172719"), i("0-441-17271-7"))
        assertEquals(Intent.Lookup("isbn13", "9780441172719"), i("ISBN 978-0441172719"))
        assertEquals(Intent.Search("0441172718"), i("0441172718"))
    }

    @Test fun `amazon asin and url`() {
        assertEquals(Intent.Lookup("asin", "B00EDMFYD4"), i("B00EDMFYD4"))
        assertEquals(Intent.Lookup("asin", "B0986FRHTP"), i("https://www.amazon.com/Legend/dp/B0986FRHTP/?coliid=I8"))
    }

    @Test fun `release names cleaned`() {
        assertEquals(Intent.Search("The Beast 2023"), i("The.Beast.2023.1080p.WEBRip.x265-RARBG.mp4"))
        assertEquals(Intent.Search("Dollars 1971"), i("Dollars.1971.1080p.WEBRip.x265-RARBG.mp4"))
        assertEquals(Intent.Search("A HARD DAYS NIGHT"), i("A_HARD_DAYS_NIGHT.m4v"))
        assertNull(RuleInterpreter.releaseName("the beast 2023"))
    }

    @Test fun `leading kind hints`() {
        assertEquals(Intent.Search("dune", setOf(Kinds.BOOK, Kinds.AUDIOBOOK), "book dune"), i("book dune"))
        assertEquals(Intent.Search("the wire", setOf(Kinds.SERIES), "show the wire"), i("show the wire"))
        assertEquals(Intent.Search("The Truman Show"), i("The Truman Show"))
        assertEquals(Intent.Search("movie"), i("movie"))
    }

    @Test fun `franchise phrasing`() {
        assertEquals(Intent.Collection("James Bond", Intent.Search("The James Bond movies")), i("The James Bond movies"))
        assertEquals("star wars", (i("all of the star wars films") as Intent.Collection).name)
        assertEquals("Harry Potter", (i("Harry Potter collection") as Intent.Collection).name)
        assertEquals(Intent.Search("Scary Movie"), i("Scary Movie"))
        assertEquals(Intent.Search("movies"), i("movies"))
    }

    @Test fun `blank is nothing`() = assertNull(i("   "))
}
