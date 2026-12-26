package brdzai.search

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Behavior every [SearchIndex] implementation must have. Subclass and provide [newIndex]. */
abstract class SearchIndexContract {
    protected abstract fun newIndex(): SearchIndex

    private lateinit var index: SearchIndex

    private val docs = listOf(
        Doc("1", "movie", listOf("The Godfather"), 1972, people = listOf("Francis Ford Coppola"), holdingSources = listOf("nas")),
        Doc("2", "movie", listOf("Dune"), 1984),
        Doc("3", "movie", listOf("Dune"), 2021, lists = listOf("vids-wishlist")),
        Doc("4", "movie", listOf("Amélie", "Le Fabuleux Destin d'Amélie Poulain"), 2001),
        Doc("5", "book", listOf("Dune"), 1965, people = listOf("Frank Herbert"), lists = listOf("book-wishlist")),
        Doc("6", "series", listOf("The Wire"), 2002, holdingSources = listOf("nas")),
        Doc("7", "movie", listOf("1984"), 1984),
        Doc("8", "movie", listOf("The Beast"), 2023, externalIds = listOf("imdb:tt12345")),
    )

    @BeforeEach
    fun setUp() {
        index = newIndex()
        index.rebuild(docs.asSequence())
    }

    @AfterEach
    fun tearDown() = index.close()

    private fun ids(text: String, limit: Int = 20, f: (SearchQuery) -> SearchQuery = { it }) =
        index.search(f(SearchQuery(text, limit = limit))).hits.map { it.id }

    @Test fun `exact title is first`() = assertEquals("1", ids("the godfather").first())
    @Test fun `typo still matches`() = assertEquals("1", ids("godfahter").first())
    @Test fun `prefix matches`() = assertEquals("1", ids("godf").first())
    @Test fun `accents fold`() = assertEquals("4", ids("amelie").first())
    @Test fun `original title matches`() = assertEquals("4", ids("fabuleux destin").first())
    @Test fun `year in query boosts that year`() = assertEquals("3", ids("dune 2021").first())
    @Test fun `other year`() = assertEquals("2", ids("dune 1984").first())
    @Test fun `lone year is a title`() = assertEquals("7", ids("1984").first())
    @Test fun `people match`() = assertEquals("5", ids("herbert").first())
    @Test fun `kind filter`() = assertEquals(listOf("5"), ids("dune") { it.copy(kinds = setOf("book")) })
    @Test fun `owned filter`() = assertEquals(listOf("6"), ids("the wire") { it.copy(owned = true) })
    @Test fun `list filter`() = assertEquals(listOf("3"), ids("dune") { it.copy(onList = "vids-wishlist") })
    @Test fun `letters and digits run together or apart`() {
        index.upsert(listOf(Doc("9", "movie", listOf("Ikarie XB 1"), 1964), Doc("10", "movie", listOf("Ultraman X1"), 1999)))
        assertEquals("9", ids("ikarie xb1").first())
        assertEquals("10", ids("ultraman x 1").first())
    }
    @Test fun `no match is empty`() = assertTrue(ids("zzqxv").isEmpty())
    @Test fun `limit respected`() = assertEquals(1, ids("dune", limit = 1).size)

    @Test fun `hit carries display fields`() {
        val h = index.search(SearchQuery("amelie")).hits.first()
        assertEquals(SearchHit("4", "movie", "Amélie", 2001, h.score), h)
    }

    @Test fun `upsert replaces`() {
        index.upsert(listOf(Doc("2", "movie", listOf("Dune: Director's Cut"), 1984)))
        assertEquals("Dune: Director's Cut", index.search(SearchQuery("dune 1984")).hits.first().title)
        assertEquals(docs.size, index.count())
    }

    @Test fun `delete removes`() {
        index.delete(listOf("8"))
        assertTrue(ids("beast").isEmpty())
    }

    @Test fun `rebuild replaces everything`() {
        index.rebuild(sequenceOf(Doc("x", "movie", listOf("Only One"))))
        assertEquals(1, index.count())
        assertTrue(ids("dune").isEmpty())
    }
}
