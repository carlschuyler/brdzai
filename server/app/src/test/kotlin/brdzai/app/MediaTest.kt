package brdzai.app

import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaTest {
    private val root = createTempDirectory("nas")
    private val media = MediaFiles(root)

    init {
        root.resolve("Movies/Alien (1979)").createDirectories()
        root.resolve("Movies/Alien (1979)/alien.mkv").writeBytes(ByteArray(10))
        root.resolve("Movies/Renamed (2001)").createDirectories()
        root.resolve("Movies/Renamed (2001)/small.mp4").writeBytes(ByteArray(5))
        root.resolve("Movies/Renamed (2001)/big.mkv").writeBytes(ByteArray(50))
        root.resolve("Movies/Renamed (2001)/notes.txt").writeBytes(ByteArray(500))
        Files.writeString(createTempDirectory("outside").resolve("secret.mkv"), "x")
    }

    @Test fun `resolves files under the root`() =
        assertEquals(root.resolve("Movies/Alien (1979)/alien.mkv").toRealPath(), media.resolve("Movies/Alien (1979)/alien.mkv")!!.toRealPath())

    @Test fun `stale name falls back to the largest video in its folder`() =
        assertEquals("big.mkv", media.resolve("Movies/Renamed (2001)/Old.Name.2001.mkv")!!.fileName.toString())

    @Test fun `never outside the root`() {
        assertNull(media.resolve("../outside/secret.mkv"))
        assertNull(media.resolve("Movies/../../x.mkv"))
        assertNull(media.resolve("/etc/passwd"))
        assertNull(media.resolve(""))
        assertNull(media.resolve("Movies/Nope (1999)/x.mkv"))
        assertNull(media.resolve("x.mkv")) // missing file at the root: no fallback to the root folder itself
    }

    @Test fun `signed urls verify, expire, and bind the file id`() {
        val now = Instant.parse("2026-12-12T00:00:00Z")
        val signer = MediaSigner("k".toByteArray(), ttlSeconds = 60, clock = Clock.fixed(now, ZoneOffset.UTC))
        val url = signer.url(42, download = false)
        val exp = Regex("exp=(\\d+)").find(url)!!.groupValues[1].toLong()
        val sig = Regex("sig=([0-9a-f]+)").find(url)!!.groupValues[1]
        assertTrue(url.startsWith("/media/42?"))
        assertTrue(signer.valid(42, exp, sig))
        assertFalse(signer.valid(43, exp, sig))
        assertFalse(signer.valid(42, exp + 1, sig))
        val later = MediaSigner("k".toByteArray(), clock = Clock.fixed(now.plusSeconds(61), ZoneOffset.UTC))
        assertFalse(later.valid(42, exp, sig))
        assertTrue(signer.url(42, download = true).startsWith("/media/42/download?"))
    }

    @Test fun `content disposition has ascii fallback and utf8 name`() =
        assertEquals("attachment; filename=\"8_.1963.mp4\"; filename*=UTF-8''8%C2%BD.1963.mp4", attachment("8½.1963.mp4"))
}
