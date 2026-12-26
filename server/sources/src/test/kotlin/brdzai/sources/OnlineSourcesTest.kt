package brdzai.sources

import brdzai.core.Database
import brdzai.core.SourceCache
import org.h2.jdbcx.JdbcDataSource
import org.jooq.SQLDialect
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OnlineSourcesTest {
    private val cache = JdbcDataSource().apply { setURL("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1") }
        .let { Database.migrate(it); SourceCache(Database.dsl(it, SQLDialect.H2)) }
    private val urls = mutableListOf<String>()

    private fun stub(routes: Map<String, String>): (String, Map<String, String>) -> String? = { url, _ ->
        urls += url
        routes.entries.firstOrNull { url.contains(it.key) }?.value?.let { OnlineSourcesTest::class.java.getResource("/$it.json")!!.readText() }
    }

    private val tmdb = TmdbSource(Tmdb("k", cache, stub(mapOf(
        "/search/multi" to "tmdb/search-multi", "/movie/348" to "tmdb/movie-348", "/tv/1438" to "tmdb/tv-1438",
        "/find/tt0078748" to "tmdb/find-movie",
        "/search/collection" to "tmdb/search-collection", "/collection/645" to "tmdb/collection-645",
    ))))

    @Test fun `tmdb collection, best-named match, release order, unreleased last`() {
        val c = tmdb.collection("james bond")!!
        assertEquals("James Bond Collection", c.name)
        assertEquals(listOf("Dr. No" to 1962, "Casino Royale" to 2006, "Bond 26" to null), c.items.map { it.title to it.year })
        assertEquals("tmdb:movie:646", c.items[0].id)
    }

    @Test fun `no collection whose name has all the words`() = assertNull(tmdb.collection("pink panther"))

    @Test fun `tmdb multi search keeps movies and series, drops people`() {
        val r = tmdb.search("alien", 5)
        assertEquals(listOf("tmdb:movie:348", "tmdb:tv:12345"), r.map { it.id })
        val alien = r[0]
        assertEquals(listOf("movie", "Alien", 1979), listOf(alien.kind, alien.title, alien.year))
        assertEquals("https://image.tmdb.org/t/p/w500/vfrQk5IPloGg1v9Rzbh2Eg3VGyM.jpg", alien.imageUrl)
        assertEquals("https://www.themoviedb.org/movie/348", alien.webUrl)
        assertEquals(listOf("series", null, null), listOf(r[1].kind, r[1].imageUrl, r[1].summary))
        assertEquals(true, urls.single().contains("include_adult=false"))
    }

    @Test fun `tmdb details carry the imdb id, for movies and tv`() {
        assertEquals("tt0078748", tmdb.details("tmdb:movie:348")!!.imdbId)
        val wire = tmdb.details("tmdb:tv:1438")!!
        assertEquals(listOf("series", "The Wire", 2002, "tt0306414"), listOf(wire.kind, wire.title, wire.year, wire.imdbId))
        assertNull(tmdb.details("tmdb:bogus"))
    }

    @Test fun `tmdb lookup by imdb id`() = assertEquals("tmdb:movie:348", tmdb.lookup("imdb", "tt0078748")!!.id)

    private val ol = OpenLibrarySource(OpenLibrary(cache, stub(mapOf(
        "/search.json" to "openlibrary/search-dune", "/works/OL893415W.json" to "openlibrary/work-OL893415W",
    ))))

    @Test fun `open library search, isbn13s, covers`() {
        val r = ol.search("dune", 5)
        assertEquals(listOf("ol:OL893415W", "ol:OL27482W"), r.map { it.id })
        val dune = r[0]
        assertEquals(listOf("Frank Herbert"), dune.people)
        assertEquals(listOf("9780441172719", "9780340960196"), dune.isbn13s)
        assertEquals("https://covers.openlibrary.org/b/id/11481354-L.jpg", dune.imageUrl)
        assertNull(r[1].imageUrl)
        assertEquals("https://openlibrary.org/search.json?q=dune&fields=key,title,author_name,first_publish_year,isbn,cover_i&limit=5", urls.single())
    }

    @Test fun `open library work details with description object`() {
        val d = ol.details("ol:OL893415W")!!
        assertEquals("Set on the desert planet Arrakis, Dune is the story of the boy Paul Atreides.", d.summary)
        assertEquals("https://covers.openlibrary.org/b/id/11481354-L.jpg", d.imageUrl)
        assertNull(ol.details("ol:../etc"))
    }

    @Test fun `responses are cached`() {
        ol.search("dune", 5); ol.search("dune", 5)
        assertEquals(1, urls.size)
    }
}
