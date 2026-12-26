package brdzai.cli

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists

/** Plays and downloads media links (absolute URLs, already signed by the server). */
object MediaClient {
    /**
     * The command that plays a URL: BRDZAI_PLAYER (e.g. "mpv", "iina"), else VLC
     * on macOS if installed, else mpv on the PATH, else the OS default opener.
     */
    fun playerCommand(url: String, env: Map<String, String> = System.getenv(), exists: (String) -> Boolean = { File(it).exists() },
                      onPath: (String) -> Boolean = ::onPath): List<String> {
        env["BRDZAI_PLAYER"]?.takeIf { it.isNotBlank() }?.let { return it.trim().split(Regex("\\s+")) + url }
        val mac = System.getProperty("os.name").startsWith("Mac")
        return when {
            mac && exists("/Applications/VLC.app") -> listOf("open", "-a", "VLC", url)
            mac && exists("/Applications/IINA.app") -> listOf("open", "-a", "IINA", url)
            onPath("mpv") -> listOf("mpv", url)
            mac -> listOf("open", url)
            else -> listOf("xdg-open", url)
        }
    }

    private fun onPath(cmd: String) = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, cmd).canExecute() }

    /** File name from Content-Disposition (filename* preferred), else the URL's last path segment. */
    fun fileName(contentDisposition: String?, url: String): String {
        val cd = contentDisposition.orEmpty()
        Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)?.let { return URLDecoder.decode(it.groupValues[1], Charsets.UTF_8) }
        Regex("filename=\"([^\"]+)\"").find(cd)?.let { return it.groupValues[1] }
        return URI(url).path.substringAfterLast('/').ifEmpty { "download" }
    }

    /** [dir]/[name], or "name (1).ext", "name (2).ext", … if taken. Strips any directory parts of [name]. */
    fun freePath(dir: Path, name: String): Path {
        val base = name.substringAfterLast('/').substringAfterLast('\\').ifEmpty { "download" }
        val stem = base.substringBeforeLast('.', base)
        val ext = if (base.contains('.')) "." + base.substringAfterLast('.') else ""
        var p = dir.resolve(base)
        var n = 1
        while (p.exists()) p = dir.resolve("$stem (${n++})$ext")
        return p
    }

    fun progress(done: Long, total: Long?, bytesPerSec: Double): String {
        val pct = total?.takeIf { it > 0 }?.let { "%3d%% ".format(done * 100 / it) } ?: ""
        val of = total?.let { " / ${size(it)}" } ?: ""
        return "$pct${size(done)}$of  ${size(bytesPerSec.toLong())}/s"
    }

    fun size(b: Long) = when {
        b >= 1L shl 30 -> "%.2f GB".format(b / (1L shl 30).toDouble())
        b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toDouble())
        else -> "${b / 1024} KB"
    }

    /** Streams [url] into [dir] with one updating progress line; returns the saved path. Partial files are removed on failure. */
    fun download(url: String, dir: Path, report: (String) -> Unit): Path {
        val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
        val res = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
        if (res.statusCode() != 200) {
            res.body().close()
            throw ApiException("download failed (HTTP ${res.statusCode()})")
        }
        val total = res.headers().firstValueAsLong("Content-Length").let { if (it.isPresent) it.asLong else null }
        val target = freePath(dir, fileName(res.headers().firstValue("Content-Disposition").orElse(null), url))
        val tmp = Files.createTempFile(dir, ".brdzai-", ".part")
        try {
            res.body().use { input ->
                Files.newOutputStream(tmp).use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    val start = System.nanoTime()
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.nanoTime()
                        if (now - lastReport > 250_000_000L) {
                            lastReport = now
                            report(progress(done, total, done / ((now - start) / 1e9).coerceAtLeast(0.001)))
                        }
                    }
                    report(progress(done, total, done / ((System.nanoTime() - start) / 1e9).coerceAtLeast(0.001)))
                }
            }
            return Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            Files.deleteIfExists(tmp)
            throw e
        }
    }
}
