package brdzai.app

import brdzai.assist.Assistant
import brdzai.core.Catalog
import brdzai.sources.ImageSizes
import brdzai.sources.Accounts
import brdzai.sources.RemoteWishlist
import brdzai.wire.ActionRequest
import brdzai.wire.ActionResult
import brdzai.wire.ChatEvents
import brdzai.wire.ChatRequest
import brdzai.wire.ErrorBody
import brdzai.wire.Health
import brdzai.wire.Me
import brdzai.wire.MessagePart
import brdzai.wire.SignInRequest
import brdzai.wire.SignInResponse
import brdzai.wire.TextPart
import brdzai.wire.WireJson
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.defaultForFilePath
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.http.content.staticFiles
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.Writer

class Deps(
    val assistant: Assistant,
    /** Who users are: sign-in and token checks. */
    val accounts: Accounts,
    val images: CardImages,
    val catalog: Catalog,
    /** Null when no media root is configured: no streaming or downloads. */
    val media: MediaFiles?,
    val signer: MediaSigner,
    /** A user's own remote wish lists, reached with their token. */
    val remoteLists: (token: String) -> Map<String, RemoteWishlist> = { emptyMap() },
    /** The built web page's folder, served at /; null: no web page. */
    val webRoot: java.io.File? = null,
    /** A demo: visitors get in only by guest link. */
    val demo: Boolean = false,
)

/** The signed-in user making a request. */
private class Caller(val username: String, val token: String)

private val log = LoggerFactory.getLogger("brdzai.app")

fun Application.module(deps: Deps) {
    install(ContentNegotiation) { json(WireJson) }
    install(PartialContent)
    install(ConditionalHeaders)
    routing {
        get("/health") { call.respond(Health("ok")) }
        // Signed URL (for players), bearer token or the web page's cookie.
        get("/media/{fileId}") { media(call, deps, download = false) }
        get("/media/{fileId}/download") { media(call, deps, download = true) }
        get("/login/guest") { guestSignIn(call, deps) }
        post("/auth/sign-in") { signIn(call, deps, cookie = false) }
        post("/auth/web-sign-in") { signIn(call, deps, cookie = true) }
        post("/auth/sign-out") {
            if (call.request.cookies[TOKEN_COOKIE] != null) call.response.cookies.append(tokenCookie(call, "", maxAge = 0))
            val token = call.token() ?: return@post call.respond(HttpStatusCode.NoContent)
            withContext(Dispatchers.IO) { deps.accounts.signOut(token) }
            call.respond(HttpStatusCode.NoContent)
        }
        get("/auth/me") {
            val token = call.token() ?: return@get call.respond(HttpStatusCode.Unauthorized, ErrorBody(SIGN_IN))
            when (val who = withContext(Dispatchers.IO) { deps.accounts.whoIs(token) }) {
                is Accounts.Who.User -> call.respond(Me(who.username))
                Accounts.Who.Invalid -> call.respond(HttpStatusCode.Unauthorized, ErrorBody(SIGN_IN))
                Accounts.Who.Unavailable -> call.respond(HttpStatusCode.ServiceUnavailable, ErrorBody(CANT_CHECK))
            }
        }
        post("/chat") { val caller = call.caller(deps) ?: return@post; chat(call, deps, caller) }
        post("/actions/{id}") {
            val caller = call.caller(deps) ?: return@post
            val id = call.parameters["id"]!!
            // Optional body: the action's input, as the user edited it, and the wanted image size.
            val body = call.receiveText().takeIf { it.isNotBlank() }
                ?.let { runCatching { WireJson.decodeFromString<ActionRequest>(it) }.getOrNull() }
            val result = runCatching { withContext(Dispatchers.IO) { deps.assistant(caller).act(id, body?.input) } }
                .getOrElse { log.error("action failed", it); ActionResult(false, listOf(TextPart("Something went wrong."))) }
            call.respond(result.copy(parts = CardImages.sized(deps.images.resolve(result.parts), ImageSizes.clamp(body?.imageSize))))
        }
        deps.webRoot?.let { staticFiles("/", it) }
    }
}

private const val SIGN_IN = "Sign in first."
private const val CANT_CHECK = "Can't check your sign-in right now; try again shortly."

private fun RoutingCall.bearer(): String? =
    request.headers[HttpHeaders.Authorization]?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
        ?.substring(7)?.trim()?.takeIf { it.isNotEmpty() }

/**
 * The web page's sign-in: the token in a cookie its scripts can't read. SameSite=Strict keeps other
 * sites from sending it, so they can't act as the user.
 */
private const val TOKEN_COOKIE = "brdzai_token"

/** The bearer token, else the web page's cookie. */
private fun RoutingCall.token(): String? = bearer() ?: request.cookies[TOKEN_COOKIE]?.takeIf { it.isNotEmpty() }

/** Secure unless the page was reached over plain http (local development); behind a proxy, as the proxy says. */
private fun tokenCookie(call: RoutingCall, value: String, maxAge: Int) = Cookie(
    TOKEN_COOKIE, value, maxAge = maxAge, path = "/", httpOnly = true,
    secure = (call.request.headers["X-Forwarded-Proto"] ?: call.request.local.scheme) == "https",
    extensions = mapOf("SameSite" to "Strict"),
)

/** Browsers keep a cookie at most 400 days; the token itself doesn't expire. */
private const val COOKIE_MAX_AGE = 400 * 24 * 3600

/** The signed-in caller, or null after answering 401 (no or bad token) or 503 (can't check it now). */
private suspend fun RoutingCall.caller(deps: Deps): Caller? {
    val token = token() ?: return null.also { respond(HttpStatusCode.Unauthorized, ErrorBody(SIGN_IN)) }
    return when (val who = withContext(Dispatchers.IO) { deps.accounts.whoIs(token) }) {
        is Accounts.Who.User -> Caller(who.username, token)
        Accounts.Who.Invalid -> null.also { respond(HttpStatusCode.Unauthorized, ErrorBody(SIGN_IN)) }
        Accounts.Who.Unavailable -> null.also { respond(HttpStatusCode.ServiceUnavailable, ErrorBody(CANT_CHECK)) }
    }
}

private fun Deps.assistant(caller: Caller): Assistant =
    remoteLists(caller.token).takeIf { it.isNotEmpty() }?.let { assistant.forUser(it) } ?: assistant

/** [cookie]: the web page's sign-in, which gets the token as a cookie and only the username in the reply. */
private suspend fun signIn(call: RoutingCall, deps: Deps, cookie: Boolean) {
    if (deps.demo) return call.respond(HttpStatusCode.Unauthorized, ErrorBody(DEMO_HOW_TO_GET_IN))
    val req = runCatching { call.receive<SignInRequest>() }.getOrNull()
    if (req == null || req.username.isBlank() || req.password.isEmpty()) {
        return call.respond(HttpStatusCode.BadRequest, ErrorBody("Enter your username and password."))
    }
    when (val r = withContext(Dispatchers.IO) { deps.accounts.signIn(req.username.trim(), req.password, req.device?.trim()) }) {
        is Accounts.SignIn.Ok -> if (cookie) {
            call.response.cookies.append(tokenCookie(call, r.token, COOKIE_MAX_AGE))
            call.respond(Me(r.username))
        } else call.respond(SignInResponse(r.token, r.username))
        Accounts.SignIn.Refused -> call.respond(HttpStatusCode.Unauthorized, ErrorBody("Wrong username or password."))
        Accounts.SignIn.Unavailable -> call.respond(HttpStatusCode.ServiceUnavailable, ErrorBody("Can't sign in right now; try again shortly."))
    }
}

private const val DEMO_HOW_TO_GET_IN =
    "The demo opens from a guest link, which works once. Go back to the page that sent you here and follow it again."

/** A guest's sign-in lasts a day, as the guest token does. */
private const val GUEST_COOKIE_MAX_AGE = 24 * 3600

/** `GET /login/guest?t=...` on a demo: the guest link, traded with morsor for a guest token, kept as the page's cookie. */
private suspend fun guestSignIn(call: RoutingCall, deps: Deps) {
    if (!deps.demo) return call.respond(HttpStatusCode.NotFound)
    val link = call.request.queryParameters["t"].orEmpty()
    when (val r = withContext(Dispatchers.IO) { deps.accounts.guestSignIn(link) }) {
        is Accounts.SignIn.Ok -> {
            call.response.cookies.append(tokenCookie(call, r.token, GUEST_COOKIE_MAX_AGE))
            call.respondRedirect("/")
        }
        Accounts.SignIn.Refused -> call.respondText(DEMO_HOW_TO_GET_IN, status = HttpStatusCode.Forbidden)
        Accounts.SignIn.Unavailable ->
            call.respondText("The demo can't sign you in right now; try again shortly.", status = HttpStatusCode.ServiceUnavailable)
    }
}

private suspend fun media(call: RoutingCall, deps: Deps, download: Boolean) {
    val id = call.parameters["fileId"]?.toLongOrNull()
    val q = call.request.queryParameters
    val token = call.token()
    val authorized = id != null && (deps.signer.valid(id, q["exp"]?.toLongOrNull(), q["sig"]) ||
        (token != null && withContext(Dispatchers.IO) { deps.accounts.whoIs(token) } is Accounts.Who.User))
    if (!authorized) return call.respond(HttpStatusCode.Unauthorized, ErrorBody("Link expired or not allowed."))
    val media = deps.media ?: return call.respond(HttpStatusCode.NotFound, ErrorBody("Playing and downloading aren't set up on this server."))
    val (file, _) = withContext(Dispatchers.IO) { deps.catalog.file(id!!) } ?: return call.respond(HttpStatusCode.NotFound, ErrorBody("No such file."))
    val path = withContext(Dispatchers.IO) { media.resolve(file.relPath) }
        ?: return call.respond(HttpStatusCode.NotFound, ErrorBody("That file isn't on the NAS any more (or the NAS isn't reachable)."))
    if (download) call.response.header(HttpHeaders.ContentDisposition, attachment(path.fileName.toString()))
    call.respond(LocalPathContent(path, ContentType.defaultForFilePath(path.toString())))
}

/** RFC 6266: an ASCII fallback name plus the exact UTF-8 name. */
internal fun attachment(name: String): String {
    val ascii = name.map { if (it.code in 0x20..0x7e && it != '"' && it != '\\') it else '_' }.joinToString("")
    val utf8 = java.net.URLEncoder.encode(name, Charsets.UTF_8).replace("+", "%20")
    return "attachment; filename=\"$ascii\"; filename*=UTF-8''$utf8"
}

/** Streams the reply as server-sent events: one event per part, then done. */
private suspend fun chat(call: RoutingCall, deps: Deps, caller: Caller) {
    val req = call.receive<ChatRequest>()
    call.respondTextWriter(ContentType.Text.EventStream) {
        val parts = runCatching { deps.images.resolve(withContext(Dispatchers.IO) { deps.assistant(caller).reply(req.text) }) }.getOrElse {
            log.error("chat failed", it)
            event(ChatEvents.ERROR, WireJson.encodeToString(ErrorBody("Something went wrong.")))
            return@respondTextWriter
        }
        CardImages.sized(parts, ImageSizes.clamp(req.imageSize)).forEach { event(ChatEvents.PART, WireJson.encodeToString(MessagePart.serializer(), it)) }
        event(ChatEvents.DONE, "{}")
    }
}

private fun Writer.event(name: String, data: String) {
    write("event: $name\n")
    data.lines().forEach { write("data: $it\n") }
    write("\n")
    flush()
}
