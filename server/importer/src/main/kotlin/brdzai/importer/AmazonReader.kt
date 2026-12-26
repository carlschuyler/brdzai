package brdzai.importer

import brdzai.core.Kinds
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * morsor's Amazon wish-list troves (amazon-<list name>). A mapping names the troves
 * that hold videos and what kind their items are; their videos go on the
 * Amazon video wish list. Kind [AUTO] classifies each item (mixed lists); books aren't imported.
 */
object AmazonReader {
    data class Mapping(val trove: String, val kind: String)

    const val AUTO = "auto"
    const val LIST = "amazon-video-wishlist"

    private val DATE = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US)
    private val BRACKETS = Regex("""\s*\[[^\]]*]""")
    private val PARENS = Regex("""\s*\([^)]*\)""")
    private val YEAR_PAREN = Regex("""\((\d{4})\)""")
    private val ISBN10 = Regex("^\\d{9}[\\dX]$")
    private val VIDEO_TITLE = Regex("""\b(DVD|Blu-?ray|VHS|4K UHD|Complete (Series|Season|Collection)|Season \d+)\b""", RegexOption.IGNORE_CASE)
    private val IMAGE_SIZE = Regex("""\._[^./]+_\.(jpg|png)$""")

    fun loadMapping(text: String): List<Mapping> = text.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { line ->
            val p = line.split('\t')
            require(p.size == 2) { "amazon list mapping: expected trove<TAB>kind: $line" }
            Mapping(p[0], p[1])
        }

    fun defaultMapping(): List<Mapping> =
        loadMapping(AmazonReader::class.java.getResource("/amazon-lists.tsv")!!.readText())

    fun read(troves: Troves, mapping: List<Mapping>): ReadResult {
        val records = mutableListOf<ImportRecord>()
        val skipped = mutableListOf<String>()
        for (m in mapping) {
            val doc = troves.get(m.trove) ?: run { skipped += "${m.trove}: missing"; null } ?: continue
            doc.items().forEachIndexed { i, item ->
                val title = item.text("title")
                val author = item.text("author").orEmpty()
                val asin = item.text("asin")?.removePrefix("'").orEmpty()
                val where = "${m.trove} #${i + 1}"
                if (title == null) { skipped += "$where: no title"; return@forEachIndexed }
                val kind = if (m.kind == AUTO) classify(title, author, asin) else m.kind
                when {
                    kind == null -> skipped += "$where: can't tell if book or video: $title"
                    kind in Kinds.family(Kinds.BOOK) -> skipped += "$where: book, not imported: $title"
                    else -> records += record(item.text("dateAdded"), item.text("smallImageUrl"), title, asin, kind)
                        ?: run { skipped += "$where: no title"; return@forEachIndexed }
                }
            }
        }
        return ReadResult(records, skipped)
    }

    private fun record(dateAdded: String?, imageUrl: String?, raw: String, asin: String, kind: String): ImportRecord? {
        val (title, year) = cleanTitle(raw)
        if (title.isEmpty()) return null
        return ImportRecord(
            kind = kind,
            title = title,
            year = year,
            externalIds = if (asin.isNotEmpty()) mapOf("asin" to asin) else emptyMap(),
            list = ListRec(LIST, "amazon", dateAdded?.let(::date)),
            image = imageUrl?.takeIf { it.startsWith("http") }?.let { ImageRec("poster", fullSizeImage(it), "amazon") },
        )
    }

    /**
     * Book or video, for lists that mix them. Video: "Starring …" credits or a
     * disc/season marker in the title. Book: an ISBN-10 ASIN, or any other item
     * with an author (mostly Kindle editions). Otherwise unknown (null).
     */
    fun classify(title: String, author: String, asin: String): String? = when {
        author.startsWith("Starring") -> Kinds.MOVIE
        ISBN10.matches(asin) -> Kinds.BOOK
        VIDEO_TITLE.containsMatchIn(title) -> Kinds.MOVIE
        author.isNotEmpty() -> Kinds.BOOK
        else -> null
    }

    /** "Studio 54 (1998) ( 54 ) [ PAL ]" -> ("Studio 54", 1998). Drops format notes in brackets/parens. */
    fun cleanTitle(raw: String): Pair<String, Int?> {
        val year = YEAR_PAREN.find(raw)?.groupValues?.get(1)?.toInt()
        val t = PARENS.replace(BRACKETS.replace(raw, ""), "").trim().trimEnd('-', ',', ':').trim()
        return (t.ifEmpty { raw }) to year
    }

    /** Drop Amazon's thumbnail size token: "X._SS135_.jpg" -> "X.jpg". */
    fun fullSizeImage(url: String) = IMAGE_SIZE.replace(url) { ".${it.groupValues[1]}" }

    /** "April 10, 2015" or "2016-04-10". */
    private fun date(s: String) = (runCatching { LocalDate.parse(s, DATE) }.getOrNull() ?: runCatching { LocalDate.parse(s) }.getOrNull())
        ?.atStartOfDay()?.atOffset(ZoneOffset.UTC)
}
