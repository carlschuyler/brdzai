package brdzai.sources

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MorsorWishlistTest {
    /** A stand-in morsor: one dynamic trove, title-only. */
    private val titles = mutableListOf("Dune (2021)", "Alien")
    private val requests = mutableListOf<String>()
    private var addStatus: Int? = null
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/api/troves/vids-wishlist") { ex ->
            requests += "GET ${ex.requestHeaders.getFirst("Authorization")}"
            val body = """{"id":"vids-wishlist","name":"Vids wish list","titles":[${titles.joinToString(",") { "\"$it\"" }}]}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        createContext("/api/dynamic-troves/vids-wishlist/items") { ex ->
            val sent = ex.requestBody.readBytes().decodeToString()
            requests += "${ex.requestMethod} ${ex.requestHeaders.getFirst("Authorization")} $sent"
            val title = Regex(""""title":"([^"]*)"""").find(sent)!!.groupValues[1]
            val status = addStatus ?: if (titles.any { it.equals(title, ignoreCase = true) }) 409 else { titles += title; 201 }
            ex.sendResponseHeaders(status, -1); ex.close()
        }
        start()
    }
    private var clock = Instant.parse("2026-12-24T00:00:00Z")
    private val list = MorsorWishlist("http://127.0.0.1:${server.address.port}/", "mt_secret", "vids-wishlist",
        maxAge = Duration.ofMinutes(1), now = { clock })

    @AfterTest fun stop() = server.stop(0)

    @Test fun `reads the trove with the token and matches title and year`() {
        assertTrue(list.contains("Dune", 2021))
        assertFalse(list.contains("Dune", 1984))
        assertTrue(list.contains("alien", 1979)) // listed without a year: any year
        assertEquals(listOf("GET Bearer mt_secret"), requests)
    }

    @Test fun `titles are cached, then refetched when stale`() {
        list.contains("Dune", 2021); list.contains("Alien", null)
        assertEquals(1, requests.size)
        titles += "Heat (1995)"
        assertFalse(list.contains("Heat", 1995))
        clock = clock.plusSeconds(61)
        assertTrue(list.contains("Heat", 1995))
        assertEquals(2, requests.size)
    }

    @Test fun `adds as Title (Year), reports already there and failures`() {
        assertEquals(RemoteWishlist.Added.ADDED, list.add("Infinity Chamber", 2016))
        assertEquals("""POST Bearer mt_secret {"title":"Infinity Chamber (2016)"}""", requests.last())
        assertTrue(list.contains("Infinity Chamber", 2016)) // known at once, no refetch needed
        assertEquals(RemoteWishlist.Added.ALREADY, list.add("Infinity Chamber", 2016))
        addStatus = 500
        assertEquals(RemoteWishlist.Added.FAILED, list.add("Heat", 1995))
    }

    @Test fun `unreachable morsor holds nothing and adds nothing`() {
        val gone = MorsorWishlist("http://127.0.0.1:1", "t", "vids-wishlist")
        assertFalse(gone.contains("Dune", 2021))
        assertEquals(RemoteWishlist.Added.FAILED, gone.add("Dune", 2021))
    }

    @Test fun `trove documents with items instead of titles`() {
        assertEquals(listOf("A", "B", "C"), MorsorWishlist.parseTitles(
            """{"items":["A",{"title":"B"},{"movie":{"title":"C","year":1}},{"x":1}]}"""))
        assertEquals(emptyList(), MorsorWishlist.parseTitles("""{"id":"t"}"""))
    }
}
