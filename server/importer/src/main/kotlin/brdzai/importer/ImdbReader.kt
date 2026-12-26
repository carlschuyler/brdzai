package brdzai.importer

import brdzai.core.Kinds
import java.time.LocalDate
import java.time.ZoneOffset

/** morsor's IMDb troves (imdb-*, one per IMDb list). imdb-watchlist feeds the imdb-watchlist list. */
object ImdbReader {
    const val TROVE_PREFIX = "imdb-"
    const val WATCHLIST_TROVE = "imdb-watchlist"
    const val WATCHLIST_SLUG = "imdb-watchlist"

    private val TT = Regex("^tt\\d+$")

    fun kind(titleType: String): String? = when (titleType) {
        "Movie", "TV Movie", "Short", "Video", "TV Special" -> Kinds.MOVIE
        "TV Series", "TV Mini Series" -> Kinds.SERIES
        "TV Episode" -> Kinds.EPISODE
        "Music Video" -> Kinds.VIDEO
        else -> null // podcasts, games, ...
    }

    /** [watchlistTrove]: the trove that is the IMDb watchlist. */
    fun read(troves: Troves, watchlistTrove: String = WATCHLIST_TROVE): ReadResult {
        val records = mutableListOf<ImportRecord>()
        val skipped = mutableListOf<String>()
        for (id in troves.ids().filter { it.startsWith(TROVE_PREFIX) }.sorted()) {
            val doc = troves.get(id) ?: run { skipped += "$id: missing"; null } ?: continue
            val onWatchlist = id == watchlistTrove
            for (m in doc.items()) {
                val tt = m.text("imdbId").orEmpty()
                val type = m.text("titleType").orEmpty()
                val kind = kind(type)
                val title = m.text("title")
                if (!TT.matches(tt) || kind == null || title == null) { skipped += "$id: $title ($type)"; continue }
                records += ImportRecord(
                    kind = kind,
                    title = title,
                    year = m.text("year")?.toIntOrNull(),
                    originalTitle = m.text("originalTitle")?.takeIf { it != title },
                    externalIds = mapOf("imdb" to tt),
                    authoritative = true,
                    list = if (onWatchlist) ListRec(WATCHLIST_SLUG, "imdb", date(m.text("created"))) else null,
                )
            }
        }
        return ReadResult(records, skipped)
    }

    private fun date(s: String?) = s?.let { runCatching { LocalDate.parse(it).atStartOfDay().atOffset(ZoneOffset.UTC) }.getOrNull() }
}
