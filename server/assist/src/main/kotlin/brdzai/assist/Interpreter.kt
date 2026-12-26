package brdzai.assist

import brdzai.core.Kinds

/** What the user asked for. An LLM-backed [Interpreter] can produce the same intents later. */
sealed interface Intent {
    /** Free-text search, optionally narrowed to [kinds] (a hint like "book dune"). */
    data class Search(val text: String, val kinds: Set<String> = emptySet(), val original: String = text) : Intent

    /** A franchise/collection ("the James Bond movies"); [fallback] is the plain search to run if there's no such collection. */
    data class Collection(val name: String, val fallback: Search) : Intent

    /** An identifier: imdb (tt…), isbn13, asin. */
    data class Lookup(val source: String, val value: String) : Intent
}

fun interface Interpreter {
    fun interpret(text: String): Intent?
}

/** Deterministic rules: identifiers and URLs, release-style file names, leading kind hints. */
object RuleInterpreter : Interpreter {
    private val IMDB = Regex("""\b(tt\d{7,})\b""")
    private val ISBN = Regex("""^(?:isbn[:\s]*)?([\d\- ]{9,17}[\dXx])$""", RegexOption.IGNORE_CASE)
    private val AMAZON_URL = Regex("""amazon\.[a-z.]+/(?:.*/)?(?:dp|gp/product)/([A-Z0-9]{10})""")
    private val ASIN = Regex("""^(B0[A-Z0-9]{8})$""")
    private val RELEASE_JUNK = Regex(
        """^(\d{3,4}p|web-?rip|web-?dl|webrip|bluray|blu-ray|brrip|bdrip|dvdrip|hdtv|hdrip|x26[45]|h\.?26[45]|hevc|aac|ac3|dts|remux|proper|repack|extended|unrated|criterion|10bit|imax|multi)$""",
        RegexOption.IGNORE_CASE,
    )
    private val YEAR = Regex("""^(19|20)\d{2}$""")
    private val COLLECTION = listOf(
        Regex("""^(?:all\s+(?:of\s+)?)?(?:the\s+)?(.+?)\s+(?:movies|films)$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:the\s+)?(.+?)\s+(?:collection|franchise|saga|film series|movie series)$""", RegexOption.IGNORE_CASE),
    )

    private val HINTS = listOf(
        setOf("movie", "film") to setOf(Kinds.MOVIE),
        setOf("show", "series", "tv") to setOf(Kinds.SERIES),
        setOf("book", "ebook", "novel") to setOf(Kinds.BOOK, Kinds.AUDIOBOOK),
        setOf("audiobook") to setOf(Kinds.AUDIOBOOK),
        setOf("video") to setOf(Kinds.MOVIE, Kinds.SERIES, Kinds.EPISODE, Kinds.VIDEO),
    )

    override fun interpret(text: String): Intent? {
        val t = text.trim()
        if (t.isEmpty()) return null
        IMDB.find(t)?.let { return Intent.Lookup("imdb", it.groupValues[1]) }
        AMAZON_URL.find(t)?.let { return Intent.Lookup("asin", it.groupValues[1]) }
        ASIN.matchEntire(t)?.let { return Intent.Lookup("asin", it.groupValues[1]) }
        ISBN.matchEntire(t)?.let { m -> isbn13(m.groupValues[1])?.let { return Intent.Lookup("isbn13", it) } }

        COLLECTION.firstNotNullOfOrNull { it.matchEntire(t) }?.let { m ->
            val name = m.groupValues[1].trim()
            if (name.isNotEmpty()) return Intent.Collection(name, Intent.Search(t))
        }
        val cleaned = releaseName(t) ?: t
        val words = cleaned.split(Regex("\\s+"))
        val hint = HINTS.firstOrNull { words.first().lowercase().removeSuffix(":") in it.first }
        if (hint != null && words.size > 1) {
            return Intent.Search(words.drop(1).joinToString(" "), hint.second, original = cleaned)
        }
        return Intent.Search(cleaned)
    }

    /** "The.Beast.2023.1080p.WEBRip.x265" -> "The Beast 2023"; null if it doesn't look like a release name. */
    fun releaseName(t: String): String? {
        if (t.contains(' ') || !(t.contains('.') || t.contains('_'))) return null
        val parts = t.substringBeforeLast('.').let { if (it.length < t.length - 5) t else it } // drop a file extension
            .split('.', '_').filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        for (p in parts) {
            if (RELEASE_JUNK.matches(p)) break
            out += p
            if (YEAR.matches(p) && out.size > 1) break
        }
        return out.takeIf { it.size >= 2 }?.joinToString(" ")
    }

    /** ISBN-10 or ISBN-13 (with or without dashes) -> ISBN-13, if the check digit is valid. */
    fun isbn13(raw: String): String? {
        val d = raw.replace(Regex("[\\s-]"), "").uppercase()
        return when {
            d.length == 13 && d.all { it.isDigit() } && checksum13(d.take(12)) == d[12] -> d
            d.length == 10 && d.take(9).all { it.isDigit() } && (d[9].isDigit() || d[9] == 'X') && valid10(d) ->
                (("978" + d.take(9)).let { it + checksum13(it) })
            else -> null
        }
    }

    private fun checksum13(twelve: String): Char {
        val sum = twelve.mapIndexed { i, c -> (c - '0') * if (i % 2 == 0) 1 else 3 }.sum()
        return '0' + (10 - sum % 10) % 10
    }

    private fun valid10(d: String): Boolean {
        val sum = d.mapIndexed { i, c -> (10 - i) * (if (c == 'X') 10 else c - '0') }.sum()
        return sum % 11 == 0
    }
}
