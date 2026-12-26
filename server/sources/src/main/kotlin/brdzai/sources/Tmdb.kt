package brdzai.sources

import brdzai.core.SourceCache
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * TMDB (themoviedb.org) API v3. [key] is either a v3 API key or a v4 read
 * access token (starts with "eyJ"). Responses are cached in [cache].
 * Attribution: clients must credit TMDB where its data or images appear.
 */
class Tmdb(
    private val key: String,
    private val cache: SourceCache,
    private val http: (url: String, headers: Map<String, String>) -> String? = ::httpGet,
) {
    data class Match(
        val mediaType: String,
        val tmdbId: Long,
        val title: String,
        val year: Int?,
        val posterPath: String?,
        val overview: String? = null,
        val originalTitle: String? = null,
    ) {
        val posterUrl: String? get() = posterPath?.let { "$IMAGE_BASE$POSTER_SIZE$it" }
    }

    companion object {
        const val SOURCE = "tmdb"
        const val API = "https://api.themoviedb.org/3"
        const val IMAGE_BASE = "https://image.tmdb.org/t/p/"
        const val POSTER_SIZE = "w500"
        val CACHE_AGE: Duration = Duration.ofDays(30)
        private val json = Json { ignoreUnknownKeys = true }
        private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

        fun httpGet(url: String, headers: Map<String, String>): String? {
            val b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).header("User-Agent", "brdzai/0.1")
            headers.forEach { (k, v) -> b.header(k, v) }
            val res = runCatching { client.send(b.GET().build(), HttpResponse.BodyHandlers.ofString()) }.getOrNull() ?: return null
            return res.body().takeIf { res.statusCode() == 200 }
        }
    }

    /** The movie or series with this IMDb id (tt…), if TMDB knows it. */
    fun findByImdb(imdbId: String): Match? {
        val body = get("/find/$imdbId", mapOf("external_source" to "imdb_id")) ?: return null
        val o = json.parseToJsonElement(body).jsonObject
        return o.results("movie_results").firstOrNull()?.let { match(it, "movie") }
            ?: o.results("tv_results").firstOrNull()?.let { match(it, "tv") }
    }

    /** Movies (or series, if [tv]) matching [title], optionally in [year]. */
    fun search(title: String, year: Int?, tv: Boolean): List<Match> {
        val params = buildMap {
            put("query", title)
            year?.let { put(if (tv) "first_air_date_year" else "year", it.toString()) }
        }
        val body = get(if (tv) "/search/tv" else "/search/movie", params) ?: return emptyList()
        return json.parseToJsonElement(body).jsonObject.results("results").map { match(it, if (tv) "tv" else "movie") }
    }

    /** Movies and series matching [text], in TMDB's relevance order (people are left out). */
    fun searchMulti(text: String): List<Match> {
        val body = get("/search/multi", mapOf("query" to text, "include_adult" to "false")) ?: return emptyList()
        return json.parseToJsonElement(body).jsonObject.results("results")
            .filter { it["media_type"]?.jsonPrimitive?.contentOrNull in setOf("movie", "tv") }
            .map { match(it, it["media_type"]!!.jsonPrimitive.content) }
    }

    data class Collection(val id: Long, val name: String, val parts: List<Match>)

    /** Collections (franchises, e.g. "James Bond Collection") matching [name], best first. Parts aren't included. */
    fun searchCollections(name: String): List<Pair<Long, String>> {
        val body = get("/search/collection", mapOf("query" to name)) ?: return emptyList()
        return json.parseToJsonElement(body).jsonObject.results("results").mapNotNull { o ->
            val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            id to (o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null)
        }
    }

    /** A collection with its movies, in release order (unreleased last). */
    fun collection(id: Long): Collection? {
        val body = get("/collection/$id", emptyMap()) ?: return null
        val o = json.parseToJsonElement(body).jsonObject
        val parts = o.results("parts").map { match(it, "movie") }.sortedWith(compareBy(nullsLast()) { it.year })
        return Collection(id, o["name"]?.jsonPrimitive?.contentOrNull ?: return null, parts)
    }

    data class Details(val match: Match, val imdbId: String?)

    /** One movie or series ([mediaType] "movie" or "tv"), with its IMDb id. */
    fun details(mediaType: String, id: Long): Details? {
        require(mediaType == "movie" || mediaType == "tv")
        val body = get("/$mediaType/$id", mapOf("append_to_response" to "external_ids")) ?: return null
        val o = json.parseToJsonElement(body).jsonObject
        val imdb = (o["external_ids"] as? JsonObject)?.get("imdb_id")?.jsonPrimitive?.contentOrNull
            ?: o["imdb_id"]?.jsonPrimitive?.contentOrNull
        return Details(match(o, mediaType), imdb?.takeIf { it.startsWith("tt") })
    }

    private fun JsonObject.results(name: String) = this[name]?.jsonArray?.map { it.jsonObject }.orEmpty()

    private fun match(o: JsonObject, mediaType: String): Match {
        val s = { k: String -> o[k]?.jsonPrimitive?.contentOrNull }
        val date = s("release_date") ?: s("first_air_date")
        return Match(
            mediaType = mediaType,
            tmdbId = o["id"]!!.jsonPrimitive.longOrNull!!,
            title = s("title") ?: s("name") ?: "",
            year = date?.take(4)?.toIntOrNull(),
            posterPath = s("poster_path"),
            overview = s("overview")?.takeIf { it.isNotBlank() },
            originalTitle = s("original_title") ?: s("original_name"),
        )
    }

    /** Cached GET; the cache key never includes credentials. Failures aren't cached. */
    private fun get(path: String, params: Map<String, String>): String? {
        val query = params.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }
        val cacheKey = if (query.isEmpty()) path else "$path?$query"
        cache.get(SOURCE, cacheKey, CACHE_AGE)?.let { return it }
        val bearer = key.startsWith("eyJ")
        val url = API + path + "?" + listOfNotNull(query.ifEmpty { null }, if (bearer) null else "api_key=$key").joinToString("&")
        val headers = if (bearer) mapOf("Authorization" to "Bearer $key", "Accept" to "application/json") else mapOf("Accept" to "application/json")
        return http(url, headers)?.also { cache.put(SOURCE, cacheKey, it) }
    }
}
