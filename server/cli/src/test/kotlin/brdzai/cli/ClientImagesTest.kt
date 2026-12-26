package brdzai.cli

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ClientImagesTest {
    @Test fun `images load from their own URL, without the token`() {
        val seenAuth = mutableListOf<String?>()
        val cdn = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/p.jpg") { ex ->
                seenAuth += ex.requestHeaders.getFirst("Authorization")
                ex.sendResponseHeaders(200, 3); ex.responseBody.use { it.write(byteArrayOf(1, 2, 3)) }
            }
            start()
        }
        try {
            val base = "http://127.0.0.1:${cdn.address.port}"
            val client = Client("http://127.0.0.1:1", "bz_secret")
            val got = client.images(listOf("$base/p.jpg", null, "$base/missing.jpg", "file:///etc/passwd", "/images/42"))
            assertContentEquals(byteArrayOf(1, 2, 3), got[0])
            assertEquals(listOf(null, null, null, null), got.drop(1).map { it?.toList() })
            assertNull(seenAuth.single())
        } finally {
            cdn.stop(0)
        }
    }
}
