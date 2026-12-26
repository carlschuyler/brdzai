package brdzai.app

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries

/**
 * Maps catalog file paths (relative to the NAS share) to files under [root],
 * never outside it. Listings go stale when files are renamed, so a missing
 * file falls back to the largest video in the same folder.
 */
class MediaFiles(root: Path) {
    private val root: Path = root.toAbsolutePath().normalize()

    companion object {
        val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mkv", "avi", "mov", "wmv", "mpg", "mpeg", "ts", "m2ts", "webm", "flv", "vob", "divx", "ogv", "3gp")
    }

    fun resolve(relPath: String): Path? {
        val p = inside(relPath) ?: return null
        if (p.isRegularFile()) return p
        val dir = p.parent?.takeIf { it.startsWith(root) && it != root && it.isDirectory() } ?: return null
        return runCatching { dir.listDirectoryEntries() }.getOrDefault(emptyList())
            .filter { it.isRegularFile() && it.extension.lowercase() in VIDEO_EXTENSIONS && !it.fileName.toString().startsWith(".") }
            .maxByOrNull { Files.size(it) }
    }

    private fun inside(relPath: String): Path? {
        if (relPath.isBlank() || relPath.startsWith("/") || relPath.contains('\u0000')) return null
        return root.resolve(relPath).normalize().takeIf { it.startsWith(root) && it != root }
    }
}

/**
 * Signed, expiring media URLs, for players that can't send a bearer token
 * (VLC, AVPlayer, AirPlay). The secret is per server start unless configured,
 * so a restart invalidates old links.
 */
class MediaSigner(secret: ByteArray?, private val ttlSeconds: Long = 12 * 3600, private val clock: Clock = Clock.systemUTC()) {
    private val key = SecretKeySpec(secret ?: ByteArray(32).also { SecureRandom().nextBytes(it) }, "HmacSHA256")

    /** "/media/ID?exp=…&sig=…" (or "/media/ID/download?…"). */
    fun url(fileId: Long, download: Boolean): String {
        val exp = clock.instant().epochSecond + ttlSeconds
        val path = "/media/$fileId" + if (download) "/download" else ""
        return "$path?exp=$exp&sig=${sig(fileId, exp)}"
    }

    fun valid(fileId: Long, exp: Long?, sig: String?): Boolean {
        if (exp == null || sig == null || exp < clock.instant().epochSecond) return false
        return MessageDigest.isEqual(sig(fileId, exp).toByteArray(), sig.toByteArray())
    }

    private fun sig(fileId: Long, exp: Long): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(key) }
        return mac.doFinal("$fileId:$exp".toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }
}
