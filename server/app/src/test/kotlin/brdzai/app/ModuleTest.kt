package brdzai.app

import brdzai.assist.Assistant
import brdzai.core.Catalog
import brdzai.core.CatalogDocs
import brdzai.core.Database
import brdzai.sources.Accounts
import brdzai.db.tables.references.WORK
import brdzai.search.LuceneSearchIndex
import brdzai.wire.ActionResult
import brdzai.wire.CardPart
import brdzai.wire.ChoicesPart
import brdzai.wire.MessagePart
import brdzai.wire.WireJson
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.h2.jdbcx.JdbcDataSource
import org.jooq.SQLDialect
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModuleTest {
    private val ds = JdbcDataSource().apply { setURL("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1") }
    private val dsl = Database.dsl(ds, SQLDialect.H2).also {
        Database.migrate(ds)
        listOf("The Beast" to 2023, "Dune" to 1984, "Dune" to 2021).forEach { (t, y) ->
            it.insertInto(WORK, WORK.KIND, WORK.TITLE, WORK.NORM_TITLE, WORK.RELEASE_YEAR).values("movie", t, t.lowercase(), y).execute()
        }
    }
    private val index = LuceneSearchIndex.inMemory().also { it.rebuild(CatalogDocs.all(dsl)) }
    /** Stands in for the account system: password "pw"; tokens "tok-USER"; "down" can't be reached. */
    private val accounts = object : Accounts {
        val signedOut = mutableListOf<String>()
        override fun signIn(username: String, password: String, device: String?) = when {
            username == "down" -> Accounts.SignIn.Unavailable
            password == "pw" -> Accounts.SignIn.Ok("tok-$username", username)
            else -> Accounts.SignIn.Refused
        }
        override fun whoIs(token: String) = when {
            token == "tok-down" -> Accounts.Who.Unavailable
            token.startsWith("tok-") && token !in signedOut -> Accounts.Who.User(token.removePrefix("tok-"))
            else -> Accounts.Who.Invalid
        }
        override fun signOut(token: String) { signedOut += token }
    }
    private val token = "tok-me"
    private val nas = kotlin.io.path.createTempDirectory("nas").also {
        it.resolve("Movies/Beast").toFile().mkdirs()
        it.resolve("Movies/Beast/beast.mp4").toFile().writeBytes(ByteArray(1000) { i -> (i % 256).toByte() })
    }
    private val signer = MediaSigner("test".toByteArray())
    private val beastFile: Long by lazy {
        val w = dsl.select(WORK.ID).from(WORK).where(WORK.TITLE.eq("The Beast")).fetchOne(WORK.ID)!!
        val h = dsl.insertInto(brdzai.db.tables.references.HOLDING, brdzai.db.tables.references.HOLDING.WORK_ID,
            brdzai.db.tables.references.HOLDING.SOURCE, brdzai.db.tables.references.HOLDING.LABEL).values(w, "nas", "movies")
            .returningResult(brdzai.db.tables.references.HOLDING.ID).fetchOne()!!.value1()!!
        dsl.insertInto(brdzai.db.tables.references.MEDIA_FILE, brdzai.db.tables.references.MEDIA_FILE.HOLDING_ID,
            brdzai.db.tables.references.MEDIA_FILE.REL_PATH, brdzai.db.tables.references.MEDIA_FILE.SIZE_BYTES)
            .values(h, "Movies/Beast/beast.mp4", 1000L).returningResult(brdzai.db.tables.references.MEDIA_FILE.ID).fetchOne()!!.value1()!!
    }
    /** Stands in for the poster lookup: stored images, else a TMDB poster for Dune (2021) only. */
    private val posters = brdzai.sources.Posters(dsl, null)
    private val dune2021: Long by lazy {
        dsl.select(WORK.ID).from(WORK).where(WORK.TITLE.eq("Dune").and(WORK.RELEASE_YEAR.eq(2021))).fetchOne(WORK.ID)!!
    }
    private val deps = Deps(Assistant(index, Catalog(dsl)), accounts,
        CardImages({ id -> posters.imageUrl(id) ?: if (id == dune2021) "https://image.tmdb.org/t/p/w500/d.jpg" else null }),
        Catalog(dsl), MediaFiles(nas), signer)

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(deps) }
        block()
    }

    /** (event, data) pairs from an SSE body. */
    private fun events(body: String) = body.trim().split("\n\n").map { block ->
        val lines = block.lines()
        lines.first { it.startsWith("event: ") }.removePrefix("event: ") to
            lines.filter { it.startsWith("data: ") }.joinToString("\n") { it.removePrefix("data: ") }
    }

    private suspend fun ApplicationTestBuilder.chat(text: String, imageSize: Int? = null) =
        client.post("/chat") {
            bearerAuth(token); contentType(ContentType.Application.Json)
            setBody(WireJson.encodeToString(brdzai.wire.ChatRequest(text, imageSize)))
        }

    @Test fun `health is public`() = app {
        assertEquals("""{"status":"ok"}""", client.get("/health").bodyAsText())
    }

    @Test fun `chat needs a valid token`() = app {
        assertEquals(HttpStatusCode.Unauthorized, client.post("/chat").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/chat") { bearerAuth("bz_wrong") }.status)
    }

    @Test fun `a token that can't be checked is 503, not a sign-in prompt`() = app {
        assertEquals(HttpStatusCode.ServiceUnavailable, client.post("/chat") { bearerAuth("tok-down") }.status)
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/auth/me") { bearerAuth("tok-down") }.status)
    }

    private suspend fun ApplicationTestBuilder.signIn(user: String, pw: String) = client.post("/auth/sign-in") {
        contentType(ContentType.Application.Json)
        setBody(WireJson.encodeToString(brdzai.wire.SignInRequest(user, pw, "test")))
    }

    @Test fun `sign in, who am I, sign out`() = app {
        val r = signIn("alice", "pw")
        assertEquals(HttpStatusCode.OK, r.status)
        val signedIn = WireJson.decodeFromString<brdzai.wire.SignInResponse>(r.bodyAsText())
        assertEquals("alice", signedIn.username)
        assertEquals("""{"username":"alice"}""", client.get("/auth/me") { bearerAuth(signedIn.token) }.bodyAsText())
        assertEquals(HttpStatusCode.NoContent, client.post("/auth/sign-out") { bearerAuth(signedIn.token) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/auth/me") { bearerAuth(signedIn.token) }.status)
    }

    @Test fun `web sign-in keeps the token in a cookie scripts can't read`() = app {
        val r = client.post("/auth/web-sign-in") {
            contentType(ContentType.Application.Json)
            setBody(WireJson.encodeToString(brdzai.wire.SignInRequest("alice", "pw", "web")))
        }
        assertEquals("""{"username":"alice"}""", r.bodyAsText())
        val set = r.headers.getAll("Set-Cookie")!!.single()
        assertTrue(set.startsWith("brdzai_token=tok-alice;"), set)
        listOf("HttpOnly", "SameSite=Strict", "Path=/").forEach { assertTrue(it in set, set) }
        val cookie = "brdzai_token=tok-alice"
        assertEquals("""{"username":"alice"}""", client.get("/auth/me") { header("Cookie", cookie) }.bodyAsText())
        assertEquals(HttpStatusCode.OK, client.post("/chat") {
            header("Cookie", cookie); contentType(ContentType.Application.Json)
            setBody(WireJson.encodeToString(brdzai.wire.ChatRequest("dune")))
        }.status)
        val out = client.post("/auth/sign-out") { header("Cookie", cookie) }
        assertEquals(HttpStatusCode.NoContent, out.status)
        assertTrue(out.headers["Set-Cookie"]!!.contains("Max-Age=0"))
        assertEquals(HttpStatusCode.Unauthorized, client.get("/auth/me") { header("Cookie", cookie) }.status)
    }

    @Test fun `the web cookie is Secure behind an https proxy`() = app {
        val r = client.post("/auth/web-sign-in") {
            header("X-Forwarded-Proto", "https"); contentType(ContentType.Application.Json)
            setBody(WireJson.encodeToString(brdzai.wire.SignInRequest("alice", "pw", "web")))
        }
        assertTrue("Secure" in r.headers["Set-Cookie"]!!)
    }

    @Test fun `the web page is served at the root`() {
        val web = kotlin.io.path.createTempDirectory("web").toFile().also { it.resolve("index.html").writeText("<p>brdzai</p>") }
        testApplication {
            application { module(Deps(deps.assistant, accounts, deps.images, deps.catalog, null, signer, webRoot = web)) }
            assertEquals("<p>brdzai</p>", client.get("/").bodyAsText())
            assertEquals("""{"status":"ok"}""", client.get("/health").bodyAsText())
        }
    }

    @Test fun `sign-in failures say which kind`() = app {
        assertEquals(HttpStatusCode.Unauthorized, signIn("alice", "nope").status)
        assertEquals(HttpStatusCode.ServiceUnavailable, signIn("down", "pw").status)
        assertEquals(HttpStatusCode.BadRequest, signIn("alice", "").status)
    }

    @Test fun `chat streams parts`() = app {
        val r = chat("the beast")
        assertEquals(ContentType.Text.EventStream, r.contentType()?.withoutParameters())
        val ev = events(r.bodyAsText())
        assertEquals(listOf("part", "done"), ev.map { it.first })
        assertEquals("The Beast", (WireJson.decodeFromString(MessagePart.serializer(), ev[0].second) as CardPart).title)
    }

    @Test fun `choice action shows the card`() = app {
        val ev = events(chat("dune").bodyAsText())
        val choices = WireJson.decodeFromString(MessagePart.serializer(), ev[0].second) as ChoicesPart
        val actionId = choices.options.first { it.year == 2021 }.actions.single().id
        val res = WireJson.decodeFromString<ActionResult>(client.post("/actions/$actionId") { bearerAuth(token) }.bodyAsText())
        assertEquals(2021, (res.parts.single() as CardPart).year)
    }

    @Test fun `cards link images on their CDN, thumbnail at the size asked for`() = app {
        val beast = dsl.select(WORK.ID).from(WORK).where(WORK.TITLE.eq("The Beast")).fetchOne(WORK.ID)!!
        dsl.insertInto(brdzai.db.tables.references.IMAGE, brdzai.db.tables.references.IMAGE.WORK_ID,
            brdzai.db.tables.references.IMAGE.KIND, brdzai.db.tables.references.IMAGE.URL, brdzai.db.tables.references.IMAGE.SOURCE)
            .values(beast, "poster", "https://m.media-amazon.com/images/I/beast.jpg", "amazon").execute()
        val ev = events(chat("the beast", imageSize = 200).bodyAsText())
        val card = WireJson.decodeFromString(MessagePart.serializer(), ev[0].second) as CardPart
        assertEquals("https://m.media-amazon.com/images/I/beast.jpg", card.imageUrl)
        assertEquals("https://m.media-amazon.com/images/I/beast._SL200_.jpg", card.thumbUrl)
        assertEquals(HttpStatusCode.NotFound, client.get("/images/$beast") { bearerAuth(token) }.status) // no image proxy
    }

    @Test fun `images are looked up for cards without one, in choices too`() = app {
        val choices = WireJson.decodeFromString(MessagePart.serializer(), events(chat("dune").bodyAsText())[0].second) as ChoicesPart
        val byYear = choices.options.associateBy { it.year }
        assertEquals("https://image.tmdb.org/t/p/w500/d.jpg", byYear[2021]!!.imageUrl)
        assertEquals("https://image.tmdb.org/t/p/w342/d.jpg", byYear[2021]!!.thumbUrl) // default size
        assertEquals(null, byYear[1984]!!.imageUrl)
        assertEquals(null, byYear[1984]!!.thumbUrl)
        // Action replies get them too.
        val shown = WireJson.decodeFromString<ActionResult>(client.post("/actions/${byYear[2021]!!.actions.single().id}") {
            bearerAuth(token); contentType(ContentType.Application.Json)
            setBody(WireJson.encodeToString(brdzai.wire.ActionRequest(imageSize = 100)))
        }.bodyAsText())
        assertEquals("https://image.tmdb.org/t/p/w92/d.jpg", (shown.parts.single() as CardPart).thumbUrl)
    }

    @Test fun `media streams with ranges via signed url or token`() = app {
        val url = signer.url(beastFile, download = false)
        val whole = client.get(url)
        assertEquals(HttpStatusCode.OK, whole.status)
        assertEquals(1000, whole.readRawBytes().size)
        val part = client.get(url) { headers.append("Range", "bytes=10-19") }
        assertEquals(HttpStatusCode.PartialContent, part.status)
        assertEquals((10..19).map { it.toByte() }, part.readRawBytes().toList())
        assertEquals(HttpStatusCode.OK, client.get("/media/$beastFile") { bearerAuth(token) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/media/$beastFile").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get(url.replace("sig=", "sig=0")).status)
        val other = signer.url(beastFile + 1, download = false)
        assertEquals(HttpStatusCode.NotFound, client.get(other).status) // validly signed, but no such file
    }

    @Test fun `download names the file`() = app {
        val r = client.get(signer.url(beastFile, download = true))
        assertEquals("attachment; filename=\"beast.mp4\"; filename*=UTF-8''beast.mp4", r.headers["Content-Disposition"])
    }

    // --- demo

    private val demoAccounts = object : Accounts by accounts {
        override fun guestSignIn(link: String) =
            if (link == "good.link") Accounts.SignIn.Ok("tok-guest", "guest") else Accounts.SignIn.Refused
    }

    private fun demo(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(Deps(deps.assistant, demoAccounts, deps.images, deps.catalog, null, signer, demo = true)) }
        block()
    }

    @Test fun `on a demo a guest link signs in, and passwords don't`() = demo {
        val noRedirects = createClient { followRedirects = false }
        val r = noRedirects.get("/login/guest?t=good.link")
        assertEquals(HttpStatusCode.Found, r.status)
        assertEquals("/", r.headers["Location"])
        val set = r.headers.getAll("Set-Cookie")!!.single()
        assertTrue(set.startsWith("brdzai_token=tok-guest;"), set)
        assertTrue("Max-Age=86400" in set, set)
        assertEquals(HttpStatusCode.Forbidden, noRedirects.get("/login/guest?t=used.link").status)
        assertEquals(HttpStatusCode.Unauthorized, signIn("alice", "pw").status)
    }

    @Test fun `no guest links outside a demo`() = app {
        assertEquals(HttpStatusCode.NotFound, client.get("/login/guest?t=good.link").status)
    }
}
