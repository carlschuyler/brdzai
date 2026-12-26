package brdzai.sources

import brdzai.core.Kinds
import brdzai.core.Titles

/** Something found online that may not be in the catalog. */
data class Candidate(
    /** Source-qualified, colon-separated, no slashes: "tmdb:movie:348", "ol:OL45804W". */
    val id: String,
    val kind: String,
    val title: String,
    val year: Int?,
    val people: List<String> = emptyList(),
    val imageUrl: String? = null,
    val summary: String? = null,
    val webUrl: String? = null,
    val sourceName: String,
    val imdbId: String? = null,
    val isbn13s: List<String> = emptyList(),
    val originalTitle: String? = null,
)

/** A named group of works, e.g. a film franchise. */
data class OnlineCollection(val name: String, val items: List<Candidate>)

/** An online catalog (TMDB, Open Library, …). */
interface OnlineSource {
    /** Prefix of the ids it issues, e.g. "tmdb". */
    val prefix: String
    /** Kinds it can find. */
    val kinds: Set<String>
    fun search(text: String, limit: Int): List<Candidate>
    /** Full details for an id it issued, or null. */
    fun details(id: String): Candidate?
    /** The item with this identifier ("imdb", "isbn13", …), if the source supports and knows it. */
    fun lookup(source: String, value: String): Candidate? = null
    /** The collection (franchise) best matching [name], if the source has such things. */
    fun collection(name: String): OnlineCollection? = null
}

class TmdbSource(private val tmdb: Tmdb) : OnlineSource {
    override val prefix = "tmdb"
    override val kinds = Kinds.family(Kinds.MOVIE)

    override fun search(text: String, limit: Int) = tmdb.searchMulti(text).take(limit).map { candidate(it, null) }

    override fun details(id: String): Candidate? {
        val (_, type, num) = id.split(':').takeIf { it.size == 3 } ?: return null
        val d = tmdb.details(type, num.toLongOrNull() ?: return null) ?: return null
        return candidate(d.match, d.imdbId)
    }

    override fun lookup(source: String, value: String): Candidate? =
        if (source == "imdb") tmdb.findByImdb(value)?.let { details("tmdb:${it.mediaType}:${it.tmdbId}") } else null

    override fun collection(name: String): OnlineCollection? {
        val found = tmdb.searchCollections(name)
        if (found.isEmpty()) return null
        // Prefer a collection whose name contains every word asked for ("james bond" -> "James Bond Collection").
        val words = Titles.normalize(name).split(' ').filter { it.isNotEmpty() }
        val best = found.firstOrNull { (_, n) -> Titles.normalize(n).split(' ').containsAll(words) } ?: return null
        val c = tmdb.collection(best.first) ?: return null
        return OnlineCollection(c.name, c.parts.map { candidate(it, null) })
    }

    private fun candidate(m: Tmdb.Match, imdbId: String?) = Candidate(
        id = "tmdb:${m.mediaType}:${m.tmdbId}",
        kind = if (m.mediaType == "tv") Kinds.SERIES else Kinds.MOVIE,
        title = m.title,
        year = m.year,
        imageUrl = m.posterUrl,
        summary = m.overview,
        webUrl = "https://www.themoviedb.org/${m.mediaType}/${m.tmdbId}",
        sourceName = "TMDB",
        imdbId = imdbId,
        originalTitle = m.originalTitle?.takeIf { it != m.title },
    )
}

class OpenLibrarySource(private val ol: OpenLibrary) : OnlineSource {
    override val prefix = "ol"
    override val kinds = Kinds.family(Kinds.BOOK)

    override fun search(text: String, limit: Int) = ol.search(text, limit).map(::candidate)

    override fun details(id: String): Candidate? = id.removePrefix("ol:").takeIf { it.matches(Regex("OL\\d+W")) }
        ?.let(ol::work)?.let(::candidate)

    override fun lookup(source: String, value: String): Candidate? =
        if (source == "isbn13") ol.search(value, 1).firstOrNull()?.let(::candidate) else null

    private fun candidate(d: OpenLibrary.Doc) = Candidate(
        id = "ol:${d.key}",
        kind = Kinds.BOOK,
        title = d.title,
        year = d.year,
        people = d.authors,
        imageUrl = d.coverUrl,
        summary = d.description,
        webUrl = d.webUrl,
        sourceName = "Open Library",
        isbn13s = d.isbns.mapNotNull(::toIsbn13).distinct(),
    )

    private fun toIsbn13(s: String): String? = when {
        s.length == 13 && s.all(Char::isDigit) -> s
        s.length == 10 && s.take(9).all(Char::isDigit) -> ("978" + s.take(9)).let { core ->
            core + ('0' + (10 - core.mapIndexed { i, c -> (c - '0') * if (i % 2 == 0) 1 else 3 }.sum() % 10) % 10)
        }
        else -> null
    }
}
