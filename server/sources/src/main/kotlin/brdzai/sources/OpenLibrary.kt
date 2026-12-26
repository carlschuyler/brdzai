package brdzai.sources

import brdzai.core.SourceCache
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.time.Duration

/** Open Library (openlibrary.org): book search and covers. No key needed. Responses are cached. */
class OpenLibrary(
    private val cache: SourceCache,
    private val http: (url: String, headers: Map<String, String>) -> String? = Tmdb::httpGet,
) {
    /** One work. [key] is the bare work id, e.g. "OL45804W". */
    data class Doc(
        val key: String,
        val title: String,
        val authors: List<String>,
        val year: Int?,
        val isbns: List<String>,
        val coverId: Long?,
        val description: String? = null,
    ) {
        val coverUrl: String? get() = coverId?.let { "$COVERS/b/id/$it-L.jpg" }
        val webUrl: String get() = "$SITE/works/$key"
    }

    companion object {
        const val SOURCE = "openlibrary"
        const val SITE = "https://openlibrary.org"
        const val COVERS = "https://covers.openlibrary.org"
        val CACHE_AGE: Duration = Duration.ofDays(14)
        private val json = Json { ignoreUnknownKeys = true }

        /** Cover by ISBN; the host answers 404 when it has none (default=false). */
        fun isbnCoverUrl(isbn13: String) = "$COVERS/b/isbn/$isbn13-L.jpg?default=false"
    }

    fun search(text: String, limit: Int = 5): List<Doc> {
        val path = "/search.json?q=${enc(text)}&fields=key,title,author_name,first_publish_year,isbn,cover_i&limit=$limit"
        val body = get(path) ?: return emptyList()
        val docs = json.parseToJsonElement(body).jsonObject["docs"] as? JsonArray ?: return emptyList()
        return docs.map { it.jsonObject }.mapNotNull { o ->
            val key = o.str("key")?.substringAfterLast('/') ?: return@mapNotNull null
            Doc(
                key = key,
                title = o.str("title") ?: return@mapNotNull null,
                authors = o.strings("author_name"),
                year = o["first_publish_year"]?.jsonPrimitive?.intOrNull,
                isbns = o.strings("isbn"),
                coverId = o["cover_i"]?.jsonPrimitive?.longOrNull,
            )
        }
    }

    /** A work by id (no authors: those need further requests). */
    fun work(key: String): Doc? {
        require(key.matches(Regex("OL\\d+W"))) { "not a work id: $key" }
        val o = get("/works/$key.json")?.let { json.parseToJsonElement(it).jsonObject } ?: return null
        val description = when (val d = o["description"]) {
            is JsonPrimitive -> d.contentOrNull
            is JsonObject -> d.str("value")
            else -> null
        }
        return Doc(
            key = key,
            title = o.str("title") ?: return null,
            authors = emptyList(),
            year = null,
            isbns = emptyList(),
            coverId = (o["covers"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.longOrNull?.takeIf { it > 0 },
            description = description,
        )
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.strings(k: String) = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)

    private fun get(path: String): String? {
        cache.get(SOURCE, path, CACHE_AGE)?.let { return it }
        return http(SITE + path, mapOf("Accept" to "application/json"))?.also { cache.put(SOURCE, path, it) }
    }
}
