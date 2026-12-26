package brdzai.core

import org.flywaydb.core.Flyway
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.conf.RenderQuotedNames
import org.jooq.conf.Settings
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory
import java.sql.Connection
import javax.sql.DataSource

object Database {
    /** Flyway's own table, prefixed like everything else so the database can be shared. */
    const val HISTORY_TABLE = "brdzai_flyway_schema_history"
    private const val OLD_HISTORY_TABLE = "flyway_schema_history"
    private val log = LoggerFactory.getLogger(Database::class.java)

    /**
     * Applies pending migrations: classpath:db/migration (portable SQL) and
     * classpath:db/vendor/<engine> (one engine's own SQL: postgresql, h2).
     */
    fun migrate(dataSource: DataSource) {
        val vendor = dataSource.connection.use { c -> adoptOldHistoryTable(c); vendor(c) }
        Flyway.configure()
            .dataSource(dataSource)
            .table(HISTORY_TABLE)
            .locations("classpath:db/migration", "classpath:db/vendor/$vendor")
            .failOnMissingLocations(false) // no folder for an engine that needs nothing of its own
            .load()
            .migrate()
    }

    /** The db/vendor folder for this engine: postgresql, h2. */
    private fun vendor(c: Connection): String = c.metaData.databaseProductName.lowercase().replace(" ", "")

    /**
     * A database migrated before the prefix kept Flyway's history as `flyway_schema_history`. Renamed
     * (with its key and index) before Flyway starts, as it can't be renamed while Flyway holds it.
     * Only if it is brdzai's: in a shared database another app's history table may have that name.
     */
    private fun adoptOldHistoryTable(c: Connection) {
        if (c.metaData.databaseProductName != "PostgreSQL") return
        fun exists(table: String) = c.prepareStatement("SELECT to_regclass(?) IS NOT NULL").use { st ->
            st.setString(1, table); st.executeQuery().use { it.next() && it.getBoolean(1) }
        }
        if (!exists(OLD_HISTORY_TABLE) || exists(HISTORY_TABLE)) return
        val ours = c.createStatement().use { st ->
            st.executeQuery("SELECT count(*) FROM $OLD_HISTORY_TABLE WHERE script = 'V1__init.sql' OR script = 'V2__rename_vook_to_book_wishlist.sql'")
                .use { it.next() && it.getInt(1) == 2 }
        }
        if (!ours) return
        val autoCommit = c.autoCommit
        c.autoCommit = false
        try {
            c.createStatement().use { st ->
                st.execute("ALTER TABLE $OLD_HISTORY_TABLE RENAME TO $HISTORY_TABLE")
                st.executeQuery("SELECT conname FROM pg_constraint WHERE conrelid = '$HISTORY_TABLE'::regclass AND conname NOT LIKE 'brdzai\\_%'")
                    .use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
                    .forEach { st.execute("ALTER TABLE $HISTORY_TABLE RENAME CONSTRAINT \"$it\" TO \"brdzai_$it\"") }
                st.execute("ALTER INDEX IF EXISTS ${OLD_HISTORY_TABLE}_s_idx RENAME TO ${HISTORY_TABLE}_s_idx")
            }
            c.commit()
            log.info("renamed {} to {}", OLD_HISTORY_TABLE, HISTORY_TABLE)
        } catch (e: Exception) {
            c.rollback()
            throw e
        } finally {
            c.autoCommit = autoCommit
        }
    }

    /** Names render unquoted so each database applies its own case folding (portable SQL). */
    fun dsl(dataSource: DataSource, dialect: SQLDialect): DSLContext =
        DSL.using(dataSource, dialect, Settings().withRenderQuotedNames(RenderQuotedNames.NEVER))
}
