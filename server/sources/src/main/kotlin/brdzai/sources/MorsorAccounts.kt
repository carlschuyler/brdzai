package brdzai.sources

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** Who users are: the account system brdzai trusts (sign-in, and who a token belongs to). */
interface Accounts {
    sealed interface SignIn {
        data class Ok(val token: String, val username: String) : SignIn
        data object Refused : SignIn
        data object Unavailable : SignIn
    }

    sealed interface Who {
        data class User(val username: String) : Who
        data object Invalid : Who
        data object Unavailable : Who
    }

    /** A new token for this device, if the password is right. */
    fun signIn(username: String, password: String, device: String?): SignIn

    /** A guest's token, for a guest link (on a demo); Refused when the link is bad or used. */
    fun guestSignIn(link: String): SignIn = SignIn.Unavailable

    /** Whose [token] this is. */
    fun whoIs(token: String): Who

    /** Revokes [token]. */
    fun signOut(token: String)
}

/**
 * morsor's accounts: `POST /api/auth/app-login`, `GET /api/auth/me`, `DELETE /api/tokens/current`.
 * Valid tokens are remembered for [maxAge], so most requests don't ask morsor; a revoked token
 * keeps working here until then.
 */
class MorsorAccounts(
    baseUrl: String,
    private val http: HttpClient = defaultHttp(),
    private val maxAge: Duration = Duration.ofMinutes(5),
    private val now: () -> Instant = Instant::now,
) : Accounts {
    private val base = baseUrl.trimEnd('/')
    private val known = ConcurrentHashMap<String, Pair<String, Instant>>()

    override fun signIn(username: String, password: String, device: String?): Accounts.SignIn {
        val body = JsonObject(buildMap {
            put("username", JsonPrimitive(username))
            put("password", JsonPrimitive(password))
            device?.let { put("device", JsonPrimitive(it)) }
        })
        val req = HttpRequest.newBuilder(URI.create("$base/api/auth/app-login")).timeout(TIMEOUT)
            .header("Content-Type", "application/json").header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()
        val res = runCatching { http.send(req, HttpResponse.BodyHandlers.ofString()) }
            .getOrElse { log.warn("sign-in: can't reach {}: {}", base, it.toString()); return Accounts.SignIn.Unavailable }
        return when (res.statusCode()) {
            200 -> runCatching {
                val o = Json.parseToJsonElement(res.body()).jsonObject
                Accounts.SignIn.Ok(o["token"]!!.jsonPrimitive.content, o["username"]!!.jsonPrimitive.content)
            }.getOrElse { log.warn("sign-in: unexpected reply"); Accounts.SignIn.Unavailable }
                .also { if (it is Accounts.SignIn.Ok) remember(it.token, it.username) }
            400, 401 -> Accounts.SignIn.Refused
            else -> Accounts.SignIn.Unavailable.also { log.warn("sign-in: HTTP {}", res.statusCode()) }
        }
    }

    /** morsor's `POST /api/auth/guest-token`: a guest link for a read-only guest token. */
    override fun guestSignIn(link: String): Accounts.SignIn {
        val body = JsonObject(mapOf("t" to JsonPrimitive(link)))
        val req = HttpRequest.newBuilder(URI.create("$base/api/auth/guest-token")).timeout(TIMEOUT)
            .header("Content-Type", "application/json").header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()
        val res = runCatching { http.send(req, HttpResponse.BodyHandlers.ofString()) }
            .getOrElse { log.warn("guest sign-in: can't reach {}: {}", base, it.toString()); return Accounts.SignIn.Unavailable }
        return when (res.statusCode()) {
            200 -> runCatching {
                val o = Json.parseToJsonElement(res.body()).jsonObject
                Accounts.SignIn.Ok(o["token"]!!.jsonPrimitive.content, o["username"]!!.jsonPrimitive.content)
            }.getOrElse { log.warn("guest sign-in: unexpected reply"); Accounts.SignIn.Unavailable }
                .also { if (it is Accounts.SignIn.Ok) remember(it.token, it.username) }
            400, 403 -> Accounts.SignIn.Refused
            else -> Accounts.SignIn.Unavailable.also { log.warn("guest sign-in: HTTP {}", res.statusCode()) }
        }
    }

    override fun whoIs(token: String): Accounts.Who {
        val key = hash(token)
        known[key]?.let { (user, at) -> if (Duration.between(at, now()) < maxAge) return Accounts.Who.User(user) }
        val req = HttpRequest.newBuilder(URI.create("$base/api/auth/me")).timeout(TIMEOUT)
            .header("Authorization", "Bearer $token").header("Accept", "application/json").GET().build()
        val res = runCatching { http.send(req, HttpResponse.BodyHandlers.ofString()) }
            .getOrElse { log.warn("token check: can't reach {}: {}", base, it.toString()); return Accounts.Who.Unavailable }
        return when (res.statusCode()) {
            200 -> runCatching { Json.parseToJsonElement(res.body()).jsonObject["username"]?.jsonPrimitive?.contentOrNull }
                .getOrNull()?.let { remember(token, it); Accounts.Who.User(it) }
                ?: Accounts.Who.Unavailable.also { log.warn("token check: unexpected reply") }
            401, 403 -> Accounts.Who.Invalid.also { known.remove(key) }
            else -> Accounts.Who.Unavailable.also { log.warn("token check: HTTP {}", res.statusCode()) }
        }
    }

    override fun signOut(token: String) {
        known.remove(hash(token))
        val req = HttpRequest.newBuilder(URI.create("$base/api/tokens/current")).timeout(TIMEOUT)
            .header("Authorization", "Bearer $token").DELETE().build()
        runCatching { http.send(req, HttpResponse.BodyHandlers.discarding()) }
            .onFailure { log.warn("sign-out: can't reach {}: {}", base, it.toString()) }
    }

    private fun remember(token: String, username: String) {
        if (known.size > MAX_KNOWN) known.clear()
        known[hash(token)] = username to now()
    }

    companion object {
        private val log = LoggerFactory.getLogger(MorsorAccounts::class.java)
        private val TIMEOUT = Duration.ofSeconds(15)
        private const val MAX_KNOWN = 10_000
        fun defaultHttp(): HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
        private fun hash(token: String) =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
