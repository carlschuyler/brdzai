package brdzai.sources

import brdzai.core.Database
import brdzai.core.SourceCache
import brdzai.db.tables.references.EXTERNAL_ID
import brdzai.db.tables.references.IMAGE
import brdzai.db.tables.references.WORK
import org.h2.jdbcx.JdbcDataSource
import org.jooq.DSLContext
import org.jooq.SQLDialect
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PostersTest {
    private lateinit var dsl: DSLContext
    private val calls = mutableListOf<Pair<String, Map<String, String>>>()
    private var routes: Map<String, String> = emptyMap()

    private fun fixture(name: String) = PostersTest::class.java.getResource("/tmdb/$name.json")!!.readText()

    private fun tmdb(key: String = "k3y") = Tmdb(key, SourceCache(dsl)) { url, headers ->
        calls += url to headers
        routes.entries.firstOrNull { url.contains(it.key) }?.value?.let(::fixture)
    }

    @BeforeTest fun setUp() {
        val ds = JdbcDataSource().apply { setURL("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1") }
        Database.migrate(ds)
        dsl = Database.dsl(ds, SQLDialect.H2)
    }

    private fun work(kind: String, title: String, year: Int?, imdb: String? = null): Long {
        val id = dsl.insertInto(WORK, WORK.KIND, WORK.TITLE, WORK.NORM_TITLE, WORK.RELEASE_YEAR)
            .values(kind, title, title.lowercase(), year).returningResult(WORK.ID).fetchOne()!!.value1()!!
        imdb?.let { dsl.insertInto(EXTERNAL_ID, EXTERNAL_ID.SOURCE, EXTERNAL_ID.ID_VALUE, EXTERNAL_ID.WORK_ID).values("imdb", it, id).execute() }
        return id
    }

    @Test fun `poster by imdb id is stored, then served without asking again`() {
        routes = mapOf("/find/tt0078748" to "find-movie")
        val id = work("movie", "Alien", 1979, "tt0078748")
        val posters = Posters(dsl, tmdb())
        assertEquals("https://image.tmdb.org/t/p/w500/vfrQk5IPloGg1v9Rzbh2Eg3VGyM.jpg", posters.imageUrl(id))
        assertEquals(1, calls.size)
        assertTrue(calls[0].first.startsWith("https://api.themoviedb.org/3/find/tt0078748?external_source=imdb_id&api_key=k3y"))
        assertEquals(id, dsl.select(EXTERNAL_ID.WORK_ID).from(EXTERNAL_ID).where(EXTERNAL_ID.ID_VALUE.eq("movie/348")).fetchOne(EXTERNAL_ID.WORK_ID))
        posters.imageUrl(id)
        assertEquals(1, calls.size)
    }

    @Test fun `tv result and bearer token`() {
        routes = mapOf("/find/tt0306414" to "find-tv")
        val id = work("series", "The Wire", 2002, "tt0306414")
        assertEquals("https://image.tmdb.org/t/p/w500/4lbclFySvugI51fwsyxBTOm4DqK.jpg", Posters(dsl, tmdb("eyJtoken")).imageUrl(id))
        assertEquals("Bearer eyJtoken", calls.single().second["Authorization"])
        assertTrue("api_key" !in calls.single().first)
    }

    @Test fun `title and year must match exactly`() {
        routes = mapOf("/search/movie" to "search-movie")
        val dune21 = work("movie", "Dune", 2021)
        val dune84 = work("movie", "Dune", 1984)
        val posters = Posters(dsl, tmdb())
        assertEquals("https://image.tmdb.org/t/p/w500/d5NXSklXo0qyIYkgV94XAgMIckC.jpg", posters.imageUrl(dune21))
        assertNull(posters.imageUrl(dune84)) // TMDB has no poster for it
        assertNull(posters.imageUrl(work("movie", "Untitled", null))) // no year: no guessing
    }

    @Test fun `negative answers cached, stored images win, books and no-tmdb skip`() {
        routes = mapOf("/find/" to "find-none", "/search/movie" to "search-empty")
        val id = work("movie", "Obscure", 1950, "tt0000001")
        val posters = Posters(dsl, tmdb())
        assertNull(posters.imageUrl(id)); assertNull(posters.imageUrl(id))
        assertEquals(2, calls.size) // find by id, then title search; both cached
        dsl.insertInto(IMAGE, IMAGE.WORK_ID, IMAGE.KIND, IMAGE.URL, IMAGE.SOURCE).values(id, "poster", "https://amazon/x.jpg", "amazon").execute()
        assertEquals("https://amazon/x.jpg", posters.imageUrl(id))
        assertNull(posters.imageUrl(work("book", "Dune", 1965))) // no ISBN
        val withIsbn = work("book", "Dune", 1965)
        dsl.insertInto(EXTERNAL_ID, EXTERNAL_ID.SOURCE, EXTERNAL_ID.ID_VALUE, EXTERNAL_ID.WORK_ID).values("isbn13", "9780441172719", withIsbn).execute()
        assertEquals("https://covers.openlibrary.org/b/isbn/9780441172719-L.jpg?default=false", posters.imageUrl(withIsbn))
        assertNull(Posters(dsl, null).imageUrl(work("movie", "Alien", 1979, "tt0078748")))
        assertEquals(2, calls.size)
    }
}
