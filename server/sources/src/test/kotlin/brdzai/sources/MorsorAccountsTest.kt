package brdzai.sources

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MorsorAccountsTest {
    /** A stand-in morsor: user alice / password pw; her token is "t1" until revoked. */
    private val requests = mutableListOf<String>()
    private var valid = setOf("t1")
    private var meStatus: Int? = null
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/api/auth/app-login") { ex ->
            val sent = ex.requestBody.readBytes().decodeToString()
            requests += "login $sent"
            val ok = sent.contains(""""username":"alice"""") && sent.contains(""""password":"pw"""")
            val body = """{"token":"t1","username":"alice"}""".toByteArray()
            if (ok) { ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
            else { ex.sendResponseHeaders(401, -1); ex.close() }
        }
        createContext("/api/auth/guest-token") { ex ->
            val sent = ex.requestBody.readBytes().decodeToString()
            requests += "guest $sent"
            val body = """{"token":"g1","username":"guest"}""".toByteArray()
            if (sent == """{"t":"good.link"}""") { valid = valid + "g1"; ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
            else { ex.sendResponseHeaders(403, -1); ex.close() }
        }
        createContext("/api/auth/me") { ex ->
            val token = ex.requestHeaders.getFirst("Authorization")!!.removePrefix("Bearer ")
            requests += "me $token"
            val status = meStatus ?: if (token in valid) 200 else 401
            val body = """{"username":"alice"}""".toByteArray()
            if (status == 200) { ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
            else { ex.sendResponseHeaders(status, -1); ex.close() }
        }
        createContext("/api/tokens/current") { ex ->
            val token = ex.requestHeaders.getFirst("Authorization")!!.removePrefix("Bearer ")
            requests += "${ex.requestMethod} current $token"
            valid = valid - token
            ex.sendResponseHeaders(204, -1); ex.close()
        }
        start()
    }
    private var clock = Instant.parse("2026-12-25T00:00:00Z")
    private val accounts = MorsorAccounts("http://127.0.0.1:${server.address.port}/", maxAge = Duration.ofMinutes(5), now = { clock })

    @AfterTest fun stop() = server.stop(0)

    @Test fun `signs in with username, password and device`() {
        assertEquals(Accounts.SignIn.Ok("t1", "alice"), accounts.signIn("alice", "pw", "iPhone"))
        assertEquals("""login {"username":"alice","password":"pw","device":"iPhone"}""", requests.single())
        assertEquals(Accounts.SignIn.Refused, accounts.signIn("alice", "nope", null))
    }

    @Test fun `token checks are remembered for a while`() {
        assertEquals(Accounts.Who.User("alice"), accounts.whoIs("t1"))
        assertEquals(Accounts.Who.User("alice"), accounts.whoIs("t1"))
        assertEquals(listOf("me t1"), requests)
        clock = clock.plus(Duration.ofMinutes(6))
        assertEquals(Accounts.Who.User("alice"), accounts.whoIs("t1"))
        assertEquals(2, requests.size)
    }

    @Test fun `bad token is invalid, morsor trouble is unavailable`() {
        assertEquals(Accounts.Who.Invalid, accounts.whoIs("nope"))
        meStatus = 500
        assertEquals(Accounts.Who.Unavailable, accounts.whoIs("t1"))
        server.stop(0)
        assertEquals(Accounts.Who.Unavailable, accounts.whoIs("t2"))
        assertEquals(Accounts.SignIn.Unavailable, accounts.signIn("alice", "pw", null))
    }

    @Test fun `sign-out revokes the token and forgets it here`() {
        assertEquals(Accounts.Who.User("alice"), accounts.whoIs("t1"))
        accounts.signOut("t1")
        assertTrue("DELETE current t1" in requests)
        assertEquals(Accounts.Who.Invalid, accounts.whoIs("t1"))
    }

    @Test fun `a guest link is traded with morsor for a guest token`() {
        assertEquals(Accounts.SignIn.Ok("g1", "guest"), accounts.guestSignIn("good.link"))
        assertEquals(Accounts.SignIn.Refused, accounts.guestSignIn("used.link"))
        server.stop(0)
        assertEquals(Accounts.SignIn.Unavailable, MorsorAccounts("http://127.0.0.1:1/").guestSignIn("good.link"))
    }
}
