package brdzai.core

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.jooq.SQLDialect
import java.net.URI
import java.net.URLDecoder

/** Settings shared by the server and the importer, from environment variables. */
object Config {
    /** Where the database is and how to log in. */
    data class Db(val jdbcUrl: String, val user: String, val password: String)

    /**
     * BRDZAI_DATABASE_URL: a JDBC URL (with BRDZAI_DB_USER, BRDZAI_DB_PASSWORD), or a URL in the
     * `postgres://USER:PASSWORD@HOST[:PORT]/DB[?sslmode=require]` form hosted databases hand out
     * (e.g. Render's connection strings). Credentials in the URL win over the two variables.
     */
    val db: Db get() = if (demo && System.getenv("BRDZAI_DATABASE_URL").isNullOrBlank()) DEMO_DB
        else db(env("BRDZAI_DATABASE_URL", "jdbc:postgresql://localhost:5432/brdzai"),
            env("BRDZAI_DB_USER", "brdzai"), env("BRDZAI_DB_PASSWORD", "brdzai"))

    /**
     * BRDZAI_DEMO=true: a demo, in front of a demo morsor. Its catalog is imported from that morsor at each start,
     * into an in-memory database (unless BRDZAI_DATABASE_URL is set); visitors get in only by guest link.
     */
    val demo: Boolean get() = env("BRDZAI_DEMO", "false").equals("true", ignoreCase = true)

    private val DEMO_DB = Db("jdbc:h2:mem:brdzai-demo;DB_CLOSE_DELAY=-1", "sa", "")

    fun db(url: String, user: String, password: String): Db {
        val u = url.trim()
        if (!u.startsWith("postgres://") && !u.startsWith("postgresql://")) return Db(u, user, password)
        val uri = URI(u)
        val (urlUser, urlPassword) = uri.rawUserInfo?.split(":", limit = 2)
            ?.map { URLDecoder.decode(it, Charsets.UTF_8) }
            ?.let { it[0] to it.getOrNull(1) } ?: (null to null)
        val port = if (uri.port == -1) "" else ":${uri.port}"
        val query = uri.rawQuery?.let { "?$it" } ?: ""
        return Db("jdbc:postgresql://${uri.host}$port${uri.rawPath}$query", urlUser ?: user, urlPassword ?: password)
    }

    fun dataSource(): HikariDataSource = HikariDataSource(HikariConfig().apply {
        val d = db
        jdbcUrl = d.jdbcUrl
        username = d.user
        password = d.password
    })

    fun dialect(url: String = db.jdbcUrl): SQLDialect = when {
        url.startsWith("jdbc:postgresql:") -> SQLDialect.POSTGRES
        url.startsWith("jdbc:h2:") -> SQLDialect.H2
        else -> SQLDialect.DEFAULT
    }

    fun env(name: String, default: String): String = System.getenv(name)?.takeIf { it.isNotBlank() } ?: default
}
