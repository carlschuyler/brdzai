package brdzai.cli

import kotlin.io.path.createFile
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaClientTest {
    @Test fun `player choice`() {
        val url = "http://h/media/1?sig=x"
        assertEquals(listOf("mpv", "--fs", url), MediaClient.playerCommand(url, mapOf("BRDZAI_PLAYER" to "mpv --fs"), { false }, { false }))
        if (System.getProperty("os.name").startsWith("Mac")) {
            assertEquals(listOf("open", "-a", "VLC", url), MediaClient.playerCommand(url, emptyMap(), { it == "/Applications/VLC.app" }, { false }))
            assertEquals(listOf("mpv", url), MediaClient.playerCommand(url, emptyMap(), { false }, { it == "mpv" }))
            assertEquals(listOf("open", url), MediaClient.playerCommand(url, emptyMap(), { false }, { false }))
        }
    }

    @Test fun `file name from content disposition or url`() {
        assertEquals("8½.1963.mp4", MediaClient.fileName("attachment; filename=\"8_.1963.mp4\"; filename*=UTF-8''8%C2%BD.1963.mp4", "http://h/x"))
        assertEquals("a.mkv", MediaClient.fileName("attachment; filename=\"a.mkv\"", "http://h/x"))
        assertEquals("download", MediaClient.fileName(null, "http://h/media/1/download?sig=x"))
    }

    @Test fun `free path avoids overwriting and strips directories`() {
        val dir = createTempDirectory("dl")
        assertEquals(dir.resolve("a.mkv"), MediaClient.freePath(dir, "a.mkv"))
        dir.resolve("a.mkv").createFile()
        assertEquals(dir.resolve("a (1).mkv"), MediaClient.freePath(dir, "a.mkv"))
        assertEquals(dir.resolve("passwd"), MediaClient.freePath(dir, "../../etc/passwd"))
    }

    @Test fun `progress line`() {
        assertEquals(" 50% 512.0 MB / 1.00 GB  10.0 MB/s", MediaClient.progress(512L shl 20, 1L shl 30, 10.0 * (1 shl 20)))
        assertEquals("1.0 MB  1 KB/s", MediaClient.progress(1L shl 20, null, 1024.0))
    }
}
