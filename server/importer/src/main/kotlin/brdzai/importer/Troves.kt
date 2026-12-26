package brdzai.importer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Troves as morsor serves them: each one the JSON document it was published as. */
interface Troves {
    fun ids(): List<String>

    /** The trove's document, or null when there is no such trove. */
    fun get(id: String): JsonObject?
}

/** morsor's API (GET /api/troves, /api/troves/{id}) with a Bearer token; none for a demo, whose troves are public. */
class MorsorTroves(
    baseUrl: String,
    private val token: String?,
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
) : Troves {
    private val base = baseUrl.trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }

    override fun ids(): List<String> =
        json.parseToJsonElement(fetch("/api/troves") ?: error("morsor: no trove list")).jsonArray
            .map { it.jsonObject["id"]!!.jsonPrimitive.content }

    override fun get(id: String): JsonObject? = fetch("/api/troves/" + encode(id))?.let { json.parseToJsonElement(it).jsonObject }

    private fun fetch(path: String): String? {
        val req = HttpRequest.newBuilder(URI.create(base + path)).header("Accept", "application/json")
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .timeout(Duration.ofMinutes(2)).GET().build()
        val res = client.send(req, HttpResponse.BodyHandlers.ofString())
        return when (res.statusCode()) {
            200 -> res.body()
            404 -> null
            401 -> error("morsor refused the token (401)")
            else -> error("morsor $path: HTTP ${res.statusCode()}")
        }
    }

    companion object {
        fun encode(id: String): String = URLEncoder.encode(id, Charsets.UTF_8).replace("+", "%20")
    }
}

/** An items trove's items, unwrapped: {"items": [{"video": {...}}, ...]} -> the inner objects. */
internal fun JsonObject.items(): List<JsonObject> =
    (this["items"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.values?.firstOrNull() as? JsonObject }

/** A titles trove's titles. */
internal fun JsonObject.titles(): List<String> =
    (this["titles"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

/** A string property, trimmed; null when missing or blank. */
internal fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
