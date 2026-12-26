package brdzai.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ConfigTest {
    @Test fun `a JDBC URL is used as it is, with the separate credentials`() =
        assertEquals(Config.Db("jdbc:postgresql://localhost:5432/brdzai", "u", "p"),
            Config.db("jdbc:postgresql://localhost:5432/brdzai", "u", "p"))

    @Test fun `a hosted database's postgres URL carries its own credentials`() =
        assertEquals(Config.Db("jdbc:postgresql://dpg-abc.oregon-postgres.render.com/brdzai?sslmode=require", "brdzai_user", "s3cr:t/x"),
            Config.db("postgresql://brdzai_user:s3cr%3At%2Fx@dpg-abc.oregon-postgres.render.com/brdzai?sslmode=require", "u", "p"))

    @Test fun `port kept, credentials fall back when missing`() =
        assertEquals(Config.Db("jdbc:postgresql://db:6543/x", "u", "p"), Config.db("postgres://db:6543/x", "u", "p"))
}
