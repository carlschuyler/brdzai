package brdzai.core

import brdzai.db.tables.references.ITEM_LIST
import org.h2.jdbcx.JdbcDataSource
import org.jooq.SQLDialect
import kotlin.test.Test
import kotlin.test.assertEquals

/** V1 must run unchanged on H2 (portability check; Postgres covered later via Testcontainers). */
class MigrationTest {
    @Test
    fun `migrations apply, seed and rename the wish lists`() {
        val ds = JdbcDataSource().apply { setURL("jdbc:h2:mem:mig;DB_CLOSE_DELAY=-1") }
        Database.migrate(ds)
        val slugs = Database.dsl(ds, SQLDialect.H2)
            .select(ITEM_LIST.SLUG).from(ITEM_LIST).orderBy(ITEM_LIST.SLUG)
            .fetch(ITEM_LIST.SLUG)
        assertEquals(listOf("amazon-video-wishlist", "book-wishlist", "imdb-watchlist", "vids-wishlist"), slugs)
    }

    @Test
    fun `every table is prefixed, Flyway's too`() {
        val ds = JdbcDataSource().apply { setURL("jdbc:h2:mem:prefix;DB_CLOSE_DELAY=-1") }
        Database.migrate(ds)
        val tables = Database.dsl(ds, SQLDialect.H2)
            .fetch("SELECT table_name FROM information_schema.tables WHERE table_schema = 'PUBLIC'")
            .map { it.get(0, String::class.java).lowercase() }
        assertEquals(9, tables.size)
        assertEquals(emptyList(), tables.filterNot { it.startsWith("brdzai_") })
        assert(Database.HISTORY_TABLE in tables)
    }
}
