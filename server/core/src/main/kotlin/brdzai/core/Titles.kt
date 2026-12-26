package brdzai.core

import java.text.Normalizer

object Titles {
    private val YEAR_SUFFIX = Regex("""^(.*?)\s*\((\d{4})\)\s*$""")
    private val MARKS = Regex("\\p{M}+")
    private val APOSTROPHE = Regex("['’]")
    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val LEADING_ARTICLE = Regex("^(the|a|an) ")

    /** "Title (1971)" -> ("Title", 1971); otherwise (s, null). */
    fun splitYear(s: String): Pair<String, Int?> {
        val m = YEAR_SUFFIX.matchEntire(s.trim()) ?: return s.trim() to null
        return m.groupValues[1].trim() to m.groupValues[2].toInt()
    }

    private val SMALL = setOf("a", "an", "the", "and", "but", "or", "nor", "for", "of", "on", "in", "at", "to", "by", "as", "vs", "via")

    /**
     * Title case as typed: "the lord of the rings" -> "The Lord of the Rings". Small words stay
     * lowercase except first, last and after a colon; words with a capital already are left alone.
     */
    fun titleCase(s: String): String {
        val words = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return words.mapIndexed { i, w ->
            val edge = i == 0 || i == words.lastIndex || words[i - 1].endsWith(':')
            when {
                w.any { it.isUpperCase() } -> w
                !edge && w in SMALL -> w
                else -> w.split('-').joinToString("-") { it.replaceFirstChar(Char::uppercaseChar) }
            }
        }.joinToString(" ")
    }

    /** Key for matching the same work across sources: folded, lowercased, punctuation-free, no leading article. */
    fun normalize(s: String): String {
        val folded = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")
        val base = NON_ALNUM.replace(APOSTROPHE.replace(folded.lowercase(), "").replace("&", " and "), " ").trim()
        return LEADING_ARTICLE.replace(base, "").ifEmpty { base }
    }
}

object Kinds {
    const val MOVIE = "movie"
    const val SERIES = "series"
    const val EPISODE = "episode"
    const val VIDEO = "video" // music video, course, other non-film video
    const val BOOK = "book"
    const val AUDIOBOOK = "audiobook"

    private val VIDEO_FAMILY = setOf(MOVIE, SERIES, EPISODE, VIDEO)
    private val BOOK_FAMILY = setOf(BOOK, AUDIOBOOK)

    /** Kinds that may be the same work in different sources (a movie on IMDb vs a video file on the NAS). */
    fun family(kind: String): Set<String> = when (kind) {
        in VIDEO_FAMILY -> VIDEO_FAMILY
        in BOOK_FAMILY -> BOOK_FAMILY
        else -> setOf(kind)
    }
}
