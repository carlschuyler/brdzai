package brdzai.search

/**
 * Search facade. Postgres is the source of truth; an index is derived from it and
 * can always be rebuilt. Implementations: [LuceneSearchIndex] (more may follow:
 * Meilisearch, OpenSearch, Typesense). Every implementation must pass
 * SearchIndexContract (test fixtures).
 */
interface SearchIndex : AutoCloseable {
    fun upsert(docs: Collection<Doc>)
    fun delete(ids: Collection<String>)
    /** Replaces the whole index with [docs]. */
    fun rebuild(docs: Sequence<Doc>)
    fun search(query: SearchQuery): SearchPage
    fun count(): Int
}

data class Doc(
    val id: String,
    val kind: String,
    /** First is the display title; the rest are variants (original title, etc.). */
    val titles: List<String>,
    val year: Int? = null,
    val people: List<String> = emptyList(),
    /** "source:value", e.g. "imdb:tt0064106". */
    val externalIds: List<String> = emptyList(),
    /** Where it's held, e.g. "nas", "kindle". Empty = not owned. */
    val holdingSources: List<String> = emptyList(),
    /** List slugs it's on, e.g. "vids-wishlist". */
    val lists: List<String> = emptyList(),
) {
    init { require(titles.isNotEmpty()) { "doc $id has no title" } }
}

data class SearchQuery(
    val text: String,
    val kinds: Set<String> = emptySet(),
    /** true = only owned, false = only not owned, null = either. */
    val owned: Boolean? = null,
    val onList: String? = null,
    val limit: Int = 20,
)

data class SearchHit(
    val id: String,
    val kind: String,
    val title: String,
    val year: Int?,
    val score: Float,
)

data class SearchPage(val hits: List<SearchHit>, val total: Long)
