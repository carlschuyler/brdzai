package brdzai.core

import brdzai.db.tables.references.SOURCE_CACHE
import org.jooq.DSLContext
import java.time.Duration
import java.time.OffsetDateTime

/** Cached responses from external sources (TMDB, …), keyed by (source, request). */
class SourceCache(private val dsl: DSLContext) {
    fun get(source: String, key: String, maxAge: Duration): String? {
        val r = dsl.select(SOURCE_CACHE.BODY, SOURCE_CACHE.FETCHED_AT).from(SOURCE_CACHE)
            .where(SOURCE_CACHE.SOURCE.eq(source).and(SOURCE_CACHE.CACHE_KEY.eq(key))).fetchOne() ?: return null
        return r.value1().takeIf { r.value2()!!.isAfter(OffsetDateTime.now().minus(maxAge)) }
    }

    fun put(source: String, key: String, body: String) {
        val cond = SOURCE_CACHE.SOURCE.eq(source).and(SOURCE_CACHE.CACHE_KEY.eq(key))
        val now = OffsetDateTime.now()
        if (dsl.update(SOURCE_CACHE).set(SOURCE_CACHE.BODY, body).set(SOURCE_CACHE.FETCHED_AT, now).where(cond).execute() == 0) {
            dsl.insertInto(SOURCE_CACHE, SOURCE_CACHE.SOURCE, SOURCE_CACHE.CACHE_KEY, SOURCE_CACHE.BODY, SOURCE_CACHE.FETCHED_AT)
                .values(source, key, body, now).execute()
        }
    }
}
