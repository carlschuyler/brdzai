package brdzai.importer

import brdzai.core.CatalogDocs
import brdzai.core.Database
import brdzai.db.tables.references.LIST_ITEM
import brdzai.db.tables.references.MEDIA_FILE
import brdzai.db.tables.references.WORK
import org.h2.jdbcx.JdbcDataSource
import org.jooq.DSLContext
import org.jooq.SQLDialect
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogWriterTest {
    private lateinit var dsl: DSLContext

    @BeforeTest fun setUp() {
        val ds = JdbcDataSource().apply { setURL("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1") }
        Database.migrate(ds)
        dsl = Database.dsl(ds, SQLDialect.H2)
    }

    private fun importAll(chunkSize: Int = 500) = listOf(
        ImdbReader.read(Fixtures.troves), NasReader.read(Fixtures.troves),
        AmazonReader.read(Fixtures.troves, AmazonReader.defaultMapping()),
    ).map { CatalogWriter(dsl, chunkSize = chunkSize).write(it.records) }

    /** Everything the import wrote, ids left out. */
    private fun snapshot(): List<String> = CatalogDocs.all(dsl).toList().map { d ->
        listOf(d.titles, d.kind, d.year, d.externalIds.sorted(), d.holdingSources.sorted(), d.lists.sorted()).toString()
    }.sorted() + dsl.fetch(MEDIA_FILE).map { it.relPath!! }.sorted()

    @Test fun `sources merge onto the same works`() {
        importAll()
        val docs = CatalogDocs.all(dsl).associateBy { it.titles.first() }
        // NAS folder "A Hard Days Night (1964)" lands on IMDb's work.
        val hdn = docs.getValue("A Hard Day's Night")
        assertEquals(listOf("imdb:tt0058182"), hdn.externalIds)
        assertEquals(listOf("nas"), hdn.holdingSources)
        // Amazon "The Butcher [Blu-ray]" (no year) matches the IMDb watchlist work.
        assertEquals(setOf("imdb-watchlist", "amazon-video-wishlist"), docs.getValue("The Butcher").lists.toSet())
        assertEquals(listOf("Amélie", "Le Fabuleux Destin d'Amélie Poulain"), docs.getValue("Amélie").titles)
    }

    @Test fun `re-import is idempotent`() {
        importAll()
        val counts = { listOf(dsl.fetchCount(WORK), dsl.fetchCount(MEDIA_FILE), dsl.fetchCount(LIST_ITEM)) }
        val before = counts()
        val again = importAll()
        assertEquals(before, counts())
        assertEquals(0, again.sumOf { it.created + it.holdings + it.listItems })
    }

    @Test fun `chunk boundaries don't change the result`() {
        importAll()
        val oneChunk = snapshot()
        for (size in listOf(1, 2)) {
            setUp()
            val stats = importAll(chunkSize = size)
            assertEquals(oneChunk, snapshot(), "chunk size $size")
            assertEquals(0, importAll(chunkSize = size).sumOf { it.created + it.holdings + it.listItems }, "re-import, chunk size $size")
            assertEquals(stats.sumOf { it.files }, dsl.fetchCount(MEDIA_FILE), "chunk size $size")
        }
    }

    @Test fun `different imdb ids are different works, editions are one`() {
        fun imdb(tt: String) =
            ImportRecord(kind = "movie", title = "A Christmas Carol", year = 2020, externalIds = mapOf("imdb" to tt), authoritative = true)
        fun amazon(asin: String) = ImportRecord(kind = "movie", title = "Studio 54", year = 1998, externalIds = mapOf("asin" to asin))
        CatalogWriter(dsl).write(listOf(imdb("tt7686464"), imdb("tt9136058")))
        assertEquals(2, dsl.fetchCount(WORK))
        // Two ASINs (DVD, Blu-ray) of one film: one work.
        CatalogWriter(dsl).write(listOf(amazon("B0001"), amazon("B0002")))
        assertEquals(3, dsl.fetchCount(WORK))
    }
}
