package brdzai.sources

import brdzai.core.Kinds
import brdzai.core.Titles
import brdzai.db.tables.references.EXTERNAL_ID
import brdzai.db.tables.references.IMAGE
import brdzai.db.tables.references.WORK
import org.jooq.DSLContext

/**
 * A work's image: the stored one, else (for movies and series) a TMDB poster
 * found by IMDb id, or by exact title + year; for books, an Open Library cover
 * by ISBN (not stored: the cover host may have none). Found posters are stored,
 * so each work is looked up at most once per cache period.
 */
class Posters(private val dsl: DSLContext, private val tmdb: Tmdb?) {
    private val video = Kinds.family(Kinds.MOVIE)
    private val books = Kinds.family(Kinds.BOOK)

    private fun isbn(workId: Long) = dsl.select(EXTERNAL_ID.ID_VALUE).from(EXTERNAL_ID)
        .where(EXTERNAL_ID.WORK_ID.eq(workId).and(EXTERNAL_ID.SOURCE.eq("isbn13"))).limit(1).fetchOne(EXTERNAL_ID.ID_VALUE)

    fun imageUrl(workId: Long): String? {
        stored(workId)?.let { return it }
        val w = dsl.select(WORK.KIND, WORK.TITLE, WORK.RELEASE_YEAR).from(WORK).where(WORK.ID.eq(workId)).fetchOne() ?: return null
        val kind = w.value1()!!
        if (kind in books) return isbn(workId)?.let(OpenLibrary::isbnCoverUrl)
        if (kind !in video) return null
        val tmdb = tmdb ?: return null
        val imdb = dsl.select(EXTERNAL_ID.ID_VALUE).from(EXTERNAL_ID)
            .where(EXTERNAL_ID.WORK_ID.eq(workId).and(EXTERNAL_ID.SOURCE.eq("imdb"))).fetchOne(EXTERNAL_ID.ID_VALUE)
        val match = imdb?.let(tmdb::findByImdb) ?: byTitle(tmdb, w.value2()!!, w.value3(), kind == Kinds.SERIES)
        val url = match?.posterUrl ?: return null
        save(workId, url, match)
        return url
    }

    /** Only an exact (normalized) title and year match counts; no guessing. */
    private fun byTitle(tmdb: Tmdb, title: String, year: Int?, tv: Boolean): Tmdb.Match? {
        year ?: return null
        val norm = Titles.normalize(title)
        return tmdb.search(title, year, tv).singleOrNull { Titles.normalize(it.title) == norm && it.year == year }
    }

    private fun stored(workId: Long) =
        dsl.select(IMAGE.URL).from(IMAGE).where(IMAGE.WORK_ID.eq(workId)).orderBy(IMAGE.ID).limit(1).fetchOne(IMAGE.URL)

    private fun save(workId: Long, url: String, m: Tmdb.Match) = dsl.transaction { cfg ->
        val tx = cfg.dsl()
        if (!tx.fetchExists(IMAGE, IMAGE.WORK_ID.eq(workId))) {
            tx.insertInto(IMAGE, IMAGE.WORK_ID, IMAGE.KIND, IMAGE.URL, IMAGE.SOURCE).values(workId, "poster", url, Tmdb.SOURCE).execute()
        }
        val tmdbId = "${m.mediaType}/${m.tmdbId}"
        if (!tx.fetchExists(EXTERNAL_ID, EXTERNAL_ID.SOURCE.eq(Tmdb.SOURCE).and(EXTERNAL_ID.ID_VALUE.eq(tmdbId)))) {
            tx.insertInto(EXTERNAL_ID, EXTERNAL_ID.SOURCE, EXTERNAL_ID.ID_VALUE, EXTERNAL_ID.WORK_ID).values(Tmdb.SOURCE, tmdbId, workId).execute()
        }
    }
}
