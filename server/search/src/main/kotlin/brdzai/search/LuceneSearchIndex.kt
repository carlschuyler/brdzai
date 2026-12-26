package brdzai.search

import org.apache.lucene.analysis.Analyzer
import org.apache.lucene.analysis.LowerCaseFilter
import org.apache.lucene.analysis.miscellaneous.ASCIIFoldingFilter
import org.apache.lucene.analysis.ngram.EdgeNGramTokenFilter
import org.apache.lucene.analysis.pattern.PatternReplaceCharFilter
import org.apache.lucene.analysis.standard.StandardTokenizer
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute
import org.apache.lucene.document.Document
import org.apache.lucene.document.Field
import org.apache.lucene.document.IntPoint
import org.apache.lucene.document.StoredField
import org.apache.lucene.document.StringField
import org.apache.lucene.document.TextField
import org.apache.lucene.index.IndexWriter
import org.apache.lucene.index.IndexWriterConfig
import org.apache.lucene.index.Term
import org.apache.lucene.search.BooleanClause.Occur
import org.apache.lucene.search.BooleanQuery
import org.apache.lucene.search.BoostQuery
import org.apache.lucene.search.DisjunctionMaxQuery
import org.apache.lucene.search.FuzzyQuery
import org.apache.lucene.search.MatchAllDocsQuery
import org.apache.lucene.search.PhraseQuery
import org.apache.lucene.search.Query
import org.apache.lucene.search.SearcherManager
import org.apache.lucene.search.TermInSetQuery
import org.apache.lucene.search.TermQuery
import org.apache.lucene.store.ByteBuffersDirectory
import org.apache.lucene.store.Directory
import org.apache.lucene.store.FSDirectory
import org.apache.lucene.util.BytesRef
import java.io.Reader
import java.nio.file.Path
import java.util.regex.Pattern
import kotlin.math.ceil

/**
 * Lucene-backed [SearchIndex]. Titles are lowercased and accent-folded; an
 * edge-ngram field gives prefix matching; fuzzy terms catch typos. A 4-digit
 * year in the query boosts that year rather than matching title text.
 */
class LuceneSearchIndex private constructor(private val dir: Directory) : SearchIndex {
    private val writer = IndexWriter(dir, IndexWriterConfig(PerFieldAnalyzer).setOpenMode(IndexWriterConfig.OpenMode.CREATE_OR_APPEND))
    private val searchers = SearcherManager(writer, null)

    init { writer.commit() }

    companion object {
        fun onDisk(path: Path) = LuceneSearchIndex(FSDirectory.open(path))
        fun inMemory() = LuceneSearchIndex(ByteBuffersDirectory())

        private const val ID = "id"
        private const val KIND = "kind"
        private const val TITLE = "title"
        private const val TITLE_EXACT = "title_exact"
        private const val PREFIX = "title_prefix"
        private const val PEOPLE = "people"
        private const val YEAR = "year"
        private const val YEAR_STORED = "year_s"
        private const val DISPLAY = "display"
        private const val EXT = "ext"
        private const val HELD = "held"
        private const val OWNED = "owned"
        private const val LIST = "list"
        private val YEAR_TOKEN = Regex("^(18|19|20)\\d{2}$")
    }

    override fun upsert(docs: Collection<Doc>) {
        docs.forEach { writer.updateDocument(Term(ID, it.id), toLucene(it)) }
        commit()
    }

    override fun delete(ids: Collection<String>) {
        if (ids.isEmpty()) return
        writer.deleteDocuments(*ids.map { Term(ID, it) }.toTypedArray())
        commit()
    }

    override fun rebuild(docs: Sequence<Doc>) {
        writer.deleteAll()
        docs.forEach { writer.addDocument(toLucene(it)) }
        commit()
    }

    override fun count(): Int = withSearcher { it.indexReader.numDocs() }

    override fun search(query: SearchQuery): SearchPage {
        val q = buildQuery(query) ?: return SearchPage(emptyList(), 0)
        return withSearcher { s ->
            val top = s.search(q, query.limit.coerceIn(1, 1000))
            val stored = s.storedFields()
            val hits = top.scoreDocs.map { sd ->
                val d = stored.document(sd.doc)
                SearchHit(
                    id = d.get(ID),
                    kind = d.get(KIND),
                    title = d.get(DISPLAY),
                    year = d.getField(YEAR_STORED)?.numericValue()?.toInt(),
                    score = sd.score,
                )
            }
            SearchPage(hits, top.totalHits.value())
        }
    }

    override fun close() {
        searchers.close()
        writer.close()
        dir.close()
    }

    private fun commit() {
        writer.commit()
        searchers.maybeRefreshBlocking()
    }

    private fun <T> withSearcher(f: (org.apache.lucene.search.IndexSearcher) -> T): T {
        val s = searchers.acquire()
        try { return f(s) } finally { searchers.release(s) }
    }

    private fun toLucene(d: Doc) = Document().apply {
        add(StringField(ID, d.id, Field.Store.YES))
        add(StringField(KIND, d.kind, Field.Store.YES))
        add(StoredField(DISPLAY, d.titles.first()))
        d.titles.forEach {
            add(TextField(TITLE, it, Field.Store.NO))
            add(TextField(PREFIX, it, Field.Store.NO))
            add(StringField(TITLE_EXACT, normalizeExact(it), Field.Store.NO))
        }
        d.people.forEach { add(TextField(PEOPLE, it, Field.Store.NO)) }
        d.year?.let { add(IntPoint(YEAR, it)); add(StoredField(YEAR_STORED, it)) }
        d.externalIds.forEach { add(StringField(EXT, it, Field.Store.NO)) }
        d.holdingSources.forEach { add(StringField(HELD, it, Field.Store.NO)) }
        add(StringField(OWNED, (d.holdingSources.isNotEmpty()).toString(), Field.Store.NO))
        d.lists.forEach { add(StringField(LIST, it, Field.Store.NO)) }
    }

    private fun buildQuery(sq: SearchQuery): Query? {
        val raw = analyze(sq.text)
        val years = raw.filter { YEAR_TOKEN.matches(it) }.map { it.toInt() }
        // A lone year ("1984") is a title, not a year filter.
        val tokens = if (raw.size > years.size) raw.filterNot { YEAR_TOKEN.matches(it) } else raw
        val filters = filters(sq)
        if (tokens.isEmpty()) {
            return if (filters.isEmpty()) null else BooleanQuery.Builder().apply {
                add(MatchAllDocsQuery(), Occur.MUST); filters.forEach { add(it, Occur.FILTER) }
            }.build()
        }

        val text = BooleanQuery.Builder()
        tokens.forEachIndexed { i, t ->
            val alts = mutableListOf<Query>(
                BoostQuery(TermQuery(Term(TITLE, t)), 3f),
                BoostQuery(TermQuery(Term(PEOPLE, t)), 1f),
            )
            if (t.length >= 2) alts += BoostQuery(TermQuery(Term(PREFIX, t)), if (i == tokens.lastIndex) 2f else 1f)
            if (t.length >= 4) alts += BoostQuery(FuzzyQuery(Term(TITLE, t), if (t.length <= 5) 1 else 2), 1.5f)
            text.add(DisjunctionMaxQuery(alts, 0.1f), Occur.SHOULD)
        }
        text.setMinimumNumberShouldMatch(ceil(tokens.size * 0.75).toInt().coerceAtLeast(1))

        return BooleanQuery.Builder().apply {
            add(text.build(), Occur.MUST)
            add(BoostQuery(TermQuery(Term(TITLE_EXACT, normalizeExact(tokens.joinToString(" ")))), 6f), Occur.SHOULD)
            if (tokens.size > 1) add(BoostQuery(PhraseQuery(1, TITLE, *tokens.toTypedArray()), 3f), Occur.SHOULD)
            years.forEach { add(BoostQuery(IntPoint.newExactQuery(YEAR, it), 4f), Occur.SHOULD) }
            add(BoostQuery(TermQuery(Term(OWNED, "true")), 0.5f), Occur.SHOULD)
            filters.forEach { add(it, Occur.FILTER) }
        }.build()
    }

    private fun filters(sq: SearchQuery): List<Query> = buildList {
        if (sq.kinds.isNotEmpty()) add(TermInSetQuery(KIND, sq.kinds.map { BytesRef(it) }))
        sq.owned?.let { add(TermQuery(Term(OWNED, it.toString()))) }
        sq.onList?.let { add(TermQuery(Term(LIST, it))) }
    }

    private fun normalizeExact(s: String) = analyze(s).joinToString(" ")

    private fun analyze(s: String): List<String> = buildList {
        TextAnalyzer.tokenStream(TITLE, s).use { ts ->
            val term = ts.addAttribute(CharTermAttribute::class.java)
            ts.reset()
            while (ts.incrementToken()) add(term.toString())
            ts.end()
        }
    }
}

/** Letter↔digit boundaries are word breaks, so "XB1" and "XB 1" match each other. */
private val LETTER_DIGIT = Pattern.compile("""(?<=\p{L})(?=\p{N})|(?<=\p{N})(?=\p{L})""")
private fun splitLetterDigit(reader: Reader): Reader = PatternReplaceCharFilter(LETTER_DIGIT, " ", reader)

/** Standard tokens (letters and digits apart), lowercased, accent-folded. */
private object TextAnalyzer : Analyzer() {
    override fun initReader(fieldName: String, reader: Reader) = splitLetterDigit(reader)
    override fun createComponents(fieldName: String): TokenStreamComponents {
        val src = StandardTokenizer()
        return TokenStreamComponents(src, ASCIIFoldingFilter(LowerCaseFilter(src)))
    }
}

/** Like [TextAnalyzer] plus edge n-grams, for prefix matching at index time. */
private object PrefixAnalyzer : Analyzer() {
    override fun initReader(fieldName: String, reader: Reader) = splitLetterDigit(reader)
    override fun createComponents(fieldName: String): TokenStreamComponents {
        val src = StandardTokenizer()
        return TokenStreamComponents(src, EdgeNGramTokenFilter(ASCIIFoldingFilter(LowerCaseFilter(src)), 2, 20, true))
    }
}

private object PerFieldAnalyzer : org.apache.lucene.analysis.DelegatingAnalyzerWrapper(PER_FIELD_REUSE_STRATEGY) {
    override fun getWrappedAnalyzer(fieldName: String): Analyzer =
        if (fieldName == "title_prefix") PrefixAnalyzer else TextAnalyzer
}
