package brdzai.cli

import brdzai.wire.ActionRequest
import brdzai.wire.ActionResult
import brdzai.wire.ChatEvents
import brdzai.wire.ChatRequest
import brdzai.wire.ErrorBody
import brdzai.wire.MessagePart
import brdzai.wire.SignInRequest
import brdzai.wire.SignInResponse
import brdzai.wire.WireJson
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

class ApiException(message: String) : Exception(message)

/** [imageSize]: longest side, in pixels, wanted for card thumbnails; null: the server's default. */
class Client(val baseUrl: String, private val token: String, private val imageSize: Int? = null) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    /** Sends [text]; calls [onPart] as parts stream in. */
    fun chat(text: String, onPart: (MessagePart) -> Unit) {
        val req = request("/chat")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(WireJson.encodeToString(ChatRequest(text, imageSize))))
            .build()
        val res = send(req, HttpResponse.BodyHandlers.ofLines())
        var error: String? = null
        val parser = SseParser { event, data ->
            when (event) {
                ChatEvents.PART -> onPart(WireJson.decodeFromString(MessagePart.serializer(), data))
                ChatEvents.ERROR -> error = WireJson.decodeFromString<ErrorBody>(data).message
            }
        }
        res.body().use { lines -> lines.forEach(parser::line) }
        parser.end()
        error?.let { throw ApiException(it) }
    }

    fun act(actionId: String, input: String? = null): ActionResult {
        val req = request("/actions/" + java.net.URLEncoder.encode(actionId, Charsets.UTF_8))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(WireJson.encodeToString(ActionRequest(input, imageSize)))).build()
        return WireJson.decodeFromString(send(req, HttpResponse.BodyHandlers.ofString()).body())
    }

    /** Image bytes from an absolute [url] (cards' thumbUrl, on the image's CDN), or null if unavailable. */
    fun image(url: String): ByteArray? = images(listOf(url)).single()

    /**
     * Several images fetched concurrently, straight from their CDN; null entries
     * for missing ones. Never sends the token: these hosts aren't the server.
     */
    fun images(urls: List<String?>): List<ByteArray?> = urls.map { u ->
        u?.let { runCatching { URI.create(it) }.getOrNull() }?.takeIf { it.scheme == "https" || it.scheme == "http" }?.let {
            http.sendAsync(HttpRequest.newBuilder(it).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
                .thenApply { r -> r.body().takeIf { r.statusCode() == 200 } }
                .exceptionally { null }
        }
    }.map { it?.join() }

    /** Revokes this client's token. */
    fun signOut() {
        send(request("/auth/sign-out").POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding())
    }

    private fun request(path: String) = HttpRequest.newBuilder(URI.create(baseUrl.trimEnd('/') + path))
        .header("Authorization", "Bearer $token")

    private fun <T> send(req: HttpRequest, handler: HttpResponse.BodyHandler<T>): HttpResponse<T> {
        val res = try {
            http.send(req, handler)
        } catch (e: java.io.IOException) {
            throw ApiException("can't reach $baseUrl (${e.message ?: e.javaClass.simpleName})")
        }
        when (res.statusCode()) {
            in 200..299 -> return res
            401 -> throw ApiException(SIGNED_OUT)
            503 -> throw ApiException("the server can't check your sign-in right now; try again shortly")
            else -> throw ApiException("HTTP ${res.statusCode()} from ${req.uri()}")
        }
    }

    companion object {
        const val SIGNED_OUT = "not signed in, or the sign-in was revoked; run: brdzai login"

        /** Signs in; returns the token for this device. */
        fun signIn(baseUrl: String, username: String, password: String, device: String): SignInResponse {
            val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
            val req = HttpRequest.newBuilder(URI.create(baseUrl.trimEnd('/') + "/auth/sign-in"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(WireJson.encodeToString(SignInRequest(username, password, device)))).build()
            val res = try {
                http.send(req, HttpResponse.BodyHandlers.ofString())
            } catch (e: java.io.IOException) {
                throw ApiException("can't reach $baseUrl (${e.message ?: e.javaClass.simpleName})")
            }
            return when (res.statusCode()) {
                200 -> WireJson.decodeFromString(res.body())
                400, 401, 503 -> throw ApiException(runCatching { WireJson.decodeFromString<ErrorBody>(res.body()).message }
                    .getOrDefault("sign-in failed (HTTP ${res.statusCode()})"))
                else -> throw ApiException("sign-in failed: HTTP ${res.statusCode()} from ${req.uri()}")
            }
        }
    }
}
