package brdzai.sources

import brdzai.core.Titles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant

/** A wish list kept by another service. That service is the authority: nothing is stored here. */
interface RemoteWishlist {
    enum class Added { ADDED, ALREADY, FAILED }

    /** False when it isn't set up: no add actions are offered. */
    val available: Boolean

    /** Whether "Title (Year)" is on the list (a listed title without a year matches any year). */
    fun contains(title: String, year: Int?): Boolean

    fun add(title: String, year: Int?): Added

    /** Not set up: offers nothing, holds nothing. */
    object Unavailable : RemoteWishlist {
        override val available = false
        override fun contains(title: String, year: Int?) = false
        override fun add(title: String, year: Int?) = Added.FAILED
    }

    companion object {
        /** How a title is written to the list: "Dune (2021)". */
        fun text(title: String, year: Int?) = title.trim() + (year?.let { " ($it)" } ?: "")

        /** Whether a listed entry ("Dune (2021)" or "Dune") is this title and year. */
        fun matches(entry: String, title: String, year: Int?): Boolean {
            val (t, y) = Titles.splitYear(entry)
            return Titles.normalize(t) == Titles.normalize(title) && (y == null || year == null || y == year)
        }
    }
}

/**
 * A morsor dynamic trove, through morsor's API with a Bearer token (brdzai is
 * a regular morsor client). Reads the trove's titles, cached for [maxAge] and
 * updated after each add; adds with POST /api/dynamic-troves/{id}/items.
 */
class MorsorWishlist(
    baseUrl: String,
    private val token: String,
    private val troveId: String,
    private val maxAge: Duration = Duration.ofMinutes(1),
    private val now: () -> Instant = Instant::now,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
) : RemoteWishlist {
    private val base = baseUrl.trimEnd('/')
    private val id = URLEncoder.encode(troveId, Charsets.UTF_8).replace("+", "%20")

    @Volatile private var titles: List<String> = emptyList()
    @Volatile private var fetchedAt: Instant? = null

    override val available = true

    override fun contains(title: String, year: Int?): Boolean =
        current().any { RemoteWishlist.matches(it, title, year) }

    override fun add(title: String, year: Int?): RemoteWishlist.Added {
        val text = RemoteWishlist.text(title, year)
        val body = Json.encodeToString(JsonObject.serializer(), JsonObject(mapOf("title" to JsonPrimitive(text))))
        val req = request("/api/dynamic-troves/$id/items")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val status = runCatching { http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode() }
            .onFailure { log.warn("morsor add to {} failed", troveId, it) }.getOrNull()
        return when (status) {
            201 -> { synchronized(this) { titles = titles + text }; RemoteWishlist.Added.ADDED }
            409 -> {
                synchronized(this) { if (titles.none { RemoteWishlist.matches(it, title, year) }) titles = titles + text }
                RemoteWishlist.Added.ALREADY
            }
            else -> { if (status != null) log.warn("morsor add to {}: HTTP {}", troveId, status); RemoteWishlist.Added.FAILED }
        }
    }

    /** The cached titles, refetched when stale; on failure the last ones are kept. */
    private fun current(): List<String> {
        val at = fetchedAt
        if (at != null && at.plus(maxAge).isAfter(now())) return titles
        synchronized(this) {
            if (fetchedAt != at) return titles // another thread just refreshed
            fetch()?.let { titles = it }
            fetchedAt = now()
            return titles
        }
    }

    private fun fetch(): List<String>? {
        val req = request("/api/troves/$id").GET().build()
        val res = runCatching { http.send(req, HttpResponse.BodyHandlers.ofString()) }
            .onFailure { log.warn("morsor read of {} failed", troveId, it) }.getOrNull() ?: return null
        if (res.statusCode() != 200) {
            log.warn("morsor read of {}: HTTP {}", troveId, res.statusCode())
            return null
        }
        return runCatching { parseTitles(res.body()) }.onFailure { log.warn("morsor read of {}: bad JSON", troveId, it) }.getOrNull()
    }

    private fun request(path: String) = HttpRequest.newBuilder(URI.create(base + path))
        .header("Authorization", "Bearer $token")
        .timeout(Duration.ofSeconds(15))

    companion object {
        private val log = LoggerFactory.getLogger(MorsorWishlist::class.java)

        /**
         * A trove document's titles: `titles` (title-only troves), or `items`
         * entries that are strings, have a `title`, or wrap one object that does.
         */
        fun parseTitles(json: String): List<String> {
            val doc = Json.parseToJsonElement(json).jsonObject
            (doc["titles"] as? JsonArray)?.let { arr -> return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }
            val items = doc["items"] as? JsonArray ?: return emptyList()
            return items.mapNotNull { item ->
                when (item) {
                    is JsonPrimitive -> item.contentOrNull
                    is JsonObject -> title(item) ?: (item.values.singleOrNull() as? JsonObject)?.let(::title)
                    else -> null
                }
            }
        }

        private fun title(o: JsonObject) = (o["title"] as? JsonPrimitive)?.contentOrNull
    }
}

/**
 * One user's view of a morsor trove, by their token: each user's adds go to morsor as them.
 * Recently used ones are kept (with their cached titles); one HTTP client is shared.
 */
class MorsorWishlists(private val baseUrl: String, private val troveId: String) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    private val byToken = object : LinkedHashMap<String, MorsorWishlist>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MorsorWishlist>?) = size > 200
    }

    fun forToken(token: String): RemoteWishlist =
        synchronized(byToken) { byToken.getOrPut(token) { MorsorWishlist(baseUrl, token, troveId, http = http) } }
}
