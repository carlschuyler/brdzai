package brdzai.cli

import brdzai.wire.ActionRef
import brdzai.wire.CardPart
import brdzai.wire.ChoicesPart
import brdzai.wire.MediaPart
import brdzai.wire.MessagePart
import org.jline.utils.AttributedString
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader
import org.jline.reader.LineReaderBuilder
import org.jline.reader.UserInterruptException
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.system.exitProcess

private const val HELP = """Type what you're looking for: a title, a name, an IMDb/ISBN/Amazon id, or a file name.
  ↑/↓ Enter in a list: open the highlighted one (its picture shows on the right); a letter opens that one; a number runs that action; Esc leaves the list
  a, b, …   at the prompt: open that choice (Enter opens a)
  1, 2, …   run an action shown as [1], [2], …
  /quit     exit (or Ctrl-D / Ctrl-C)
Sign in again: brdzai login. Sign out: brdzai logout.
Movie and TV data and posters: The Movie Database (TMDB), themoviedb.org. Not endorsed or certified by TMDB.
Book data and covers: Open Library, openlibrary.org."""

fun main(args: Array<String>) {
    val home = System.getProperty("user.home")
    val url = System.getenv("BRDZAI_URL") ?: "http://localhost:8080"
    val tokenFile = Path.of(home, ".config/brdzai/token")
    val envToken = System.getenv("BRDZAI_TOKEN")?.takeIf { it.isNotBlank() }
    fun savedToken() = envToken ?: tokenFile.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    when (args.singleOrNull()) {
        "login" -> exitProcess(if (login(url, tokenFile)) 0 else 1)
        "logout" -> exitProcess(logout(url, tokenFile, savedToken()))
    }
    val token = savedToken() ?: run {
        // Interactive: sign in now. One-shot (args, or no terminal): say how.
        if (args.isNotEmpty() || System.console() == null || !login(url, tokenFile)) {
            if (args.isNotEmpty() || System.console() == null) System.err.println("brdzai: not signed in; run: brdzai login")
            exitProcess(2)
        }
        savedToken()!!
    }
    val terminal = TerminalBuilder.builder().system(true).build()
    // Ctrl-C while a reply is streaming: leave cleanly (readLine handles it itself while prompting).
    terminal.handle(Terminal.Signal.INT) {
        terminal.writer().println()
        terminal.flush()
        terminal.close()
        exitProcess(0)
    }
    // Thumbnail size, longest side in pixels.
    val thumbPx = System.getenv("BRDZAI_THUMB_PX")?.toIntOrNull()?.takeIf { it > 0 } ?: 500
    if (args.isNotEmpty()) {
        exitProcess(if (Session(Client(url, token, thumbPx), terminal).send(args.joinToString(" "))) 0 else 1)
    }
    val history = Path.of(home, ".local/state/brdzai/history").also { Files.createDirectories(it.parent) }
    val reader = LineReaderBuilder.builder().terminal(terminal).variable(LineReader.HISTORY_FILE, history).build()
    val session = Session(Client(url, token, thumbPx), terminal, interactive = true, lineReader = reader)
    terminal.writer().println("brdzai — $url   (/help for help)")
    var first = true
    while (true) {
        if (!first) terminal.writer().println() // a blank line before each prompt but the first
        first = false
        // Ctrl-C and Ctrl-D both end the session.
        val line = try { reader.readLine("› ") } catch (_: UserInterruptException) { break } catch (_: EndOfFileException) { break }
        if (!session.handle(line.trim())) break
    }
    terminal.close()
}

class Session(
    private val client: Client,
    private val terminal: Terminal,
    private val images: InlineImages? = InlineImages.detect(),
    private val box: ImageBox = ImageBox.fromEnv(),
    /** Arrow-key picker for choices; off for one-shot queries. */
    private val interactive: Boolean = false,
    /** Edits an action's input before it runs; without one the input is sent as offered. */
    private val lineReader: LineReader? = null,
) {
    private val renderer = Renderer()
    private val out get() = terminal.writer()

    /** Returns false to quit. */
    fun handle(line: String): Boolean {
        when {
            line == "/quit" || line == "/exit" -> return false
            line == "/help" -> out.println(HELP)
            line.isEmpty() -> renderer.choices.firstOrNull()?.let(::act)
            line.length == 1 && line[0] in 'a'..'z' && line[0] - 'a' < renderer.choices.size -> act(renderer.choices[line[0] - 'a'])
            line.toIntOrNull()?.let { it in 1..renderer.actions.size } == true -> act(renderer.actions[line.toInt() - 1])
            else -> send(line)
        }
        out.flush()
        return true
    }

    private val baseUrl = client.baseUrl.trimEnd('/')

    fun send(text: String): Boolean = guard {
        renderer.reset()
        val choices = mutableListOf<ChoicesPart>()
        client.chat(text) { p -> if (p is ChoicesPart) choices += p else show(p) }
        present(choices)
    }

    private fun act(a: ActionRef) {
        if (a.url != null) { open(a.url!!); return }
        val input = a.input?.let { edit(it) ?: return }
        guard {
            renderer.reset()
            val r = client.act(a.id, input)
            val media = r.parts.filterIsInstance<MediaPart>().firstOrNull()
            when {
                media != null && a.id.startsWith("play:") -> play(media)
                media != null && a.id.startsWith("download:") -> download(media)
                else -> r.parts.filter { it !is ChoicesPart }.forEach(::show)
            }
            present(r.parts.filterIsInstance<ChoicesPart>())
        }
    }

    /** The offered text, as the user edits it (Enter accepts); null if left empty or cancelled. */
    private fun edit(offered: String): String? {
        val r = lineReader ?: return offered
        out.flush()
        r.setVariable(LineReader.DISABLE_HISTORY, true)
        return try { r.readLine("  edit, Enter to add: ", null, offered).trim().ifEmpty { null } }
        catch (_: UserInterruptException) { null } catch (_: EndOfFileException) { null }
        finally { r.setVariable(LineReader.DISABLE_HISTORY, false) }
    }

    private fun show(p: MessagePart) {
        val lines = renderer.render(p).map { it.toAnsi(terminal) }
        val proto = images
        val image = if (proto != null && p is CardPart && p.thumbUrl != null)
            client.image(p.thumbUrl!!)?.let { proto.draw(it, box.cols, box.rows) } else null
        (if (image != null) SideBySide.lines(image, lines, box.cols, box.rows) else lines).forEach(out::println)
        out.flush()
    }

    /** All of a reply's choice lists as one picker (or plain lettered lines when not interactive). */
    private fun present(parts: List<ChoicesPart>) {
        if (parts.isEmpty()) return
        val rendered = parts.map { renderer.render(it) } // assigns letters
        if (!interactive) {
            rendered.flatten().forEach { out.println(it.toAnsi(terminal)) }
            out.flush()
            return
        }
        var index = 0
        val rows = rendered.flatMap { lines ->
            listOf(Picker.Row.Header(lines.first().toString())) +
                lines.drop(1).map { Picker.Row.Item(index++, it.trimLeading()) }
        }
        val thumbs = if (images != null) client.images(parts.flatMap { p -> p.options.map { it.thumbUrl } }) else emptyList()
        out.flush()
        val picked = Picker(
            write = { s -> out.print(s); out.flush() },
            readKey = { t -> reader.read(t) },
            toAnsi = { it.toAnsi(terminal) },
            images = images,
            width = terminal.width.takeIf { it > 0 } ?: 80,
            screenRows = terminal.height.takeIf { it > 0 } ?: 24,
            actionCount = renderer.actions.size,
            box = box,
        ).let { picker ->
            val saved = terminal.enterRawMode()
            try { picker.pick(rows, thumbs) } finally { terminal.setAttributes(saved) }
        }
        when (picked) {
            is Picker.Pick.Item -> act(renderer.choices[picked.index])
            is Picker.Pick.Action -> act(renderer.actions[picked.number - 1])
            null -> {}
        }
    }

    private val reader get() = terminal.reader()

    private fun AttributedString.trimLeading(): AttributedString {
        val n = toString().length - toString().trimStart().length
        return subSequence(n, length)
    }

    private fun play(m: MediaPart) {
        val cmd = MediaClient.playerCommand(baseUrl + m.streamUrl)
        out.println("▶ Playing ${m.title} in ${if (cmd[0] == "open" && cmd.size > 3) cmd[2] else cmd[0]}")
        out.flush()
        runCatching { ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start() }
            .onFailure { out.println("Couldn't start a player (${it.message}). Stream URL: ${baseUrl + m.streamUrl}") }
    }

    private fun download(m: MediaPart) {
        val dir = Path.of(System.getProperty("user.home"), "Downloads").also { Files.createDirectories(it) }
        out.println("⇩ Downloading ${m.title}" + (m.sizeBytes?.let { " (${MediaClient.size(it)})" } ?: ""))
        out.flush()
        try {
            val saved = MediaClient.download(baseUrl + m.downloadUrl, dir) { line -> out.print("\r\u001b[2K  $line"); out.flush() }
            out.println()
            out.println("  Saved to $saved")
        } catch (e: java.io.IOException) {
            out.println()
            out.println("brdzai: download failed (${e.message ?: e.javaClass.simpleName})")
        }
    }

    private fun open(url: String) {
        val cmd = if (System.getProperty("os.name").startsWith("Mac")) "open" else "xdg-open"
        runCatching { ProcessBuilder(cmd, url).inheritIO().start() }.onFailure { out.println(url) }
    }

    private fun guard(f: () -> Unit): Boolean = try {
        f(); true
    } catch (e: ApiException) {
        out.println("brdzai: ${e.message}"); out.flush(); false
    }
}

/** Asks for username and password, signs in, and saves this device's token in [tokenFile]. */
private fun login(url: String, tokenFile: Path): Boolean {
    val console = System.console() ?: run { System.err.println("brdzai: login needs a terminal"); return false }
    console.printf("Sign in to %s%n", url)
    val username = console.readLine("Username: ")?.trim().orEmpty()
    val password = console.readPassword("Password: ")?.let { String(it) }.orEmpty()
    if (username.isEmpty() || password.isEmpty()) { System.err.println("brdzai: username and password are required"); return false }
    val device = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrDefault("brdzai CLI")
    return try {
        val r = Client.signIn(url, username, password, device)
        Files.createDirectories(tokenFile.parent)
        Files.writeString(tokenFile, r.token + "\n")
        runCatching { Files.setPosixFilePermissions(tokenFile, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")) }
        System.err.println("brdzai: signed in as ${r.username}; token saved to $tokenFile")
        true
    } catch (e: ApiException) {
        System.err.println("brdzai: ${e.message}")
        false
    }
}

/** Revokes the token (if the server can be reached) and deletes [tokenFile]. Exit status. */
private fun logout(url: String, tokenFile: Path, token: String?): Int {
    if (token == null) { System.err.println("brdzai: not signed in"); return 0 }
    val failure = runCatching { Client(url, token).signOut() }.exceptionOrNull()
        ?.takeIf { (it as? ApiException)?.message != Client.SIGNED_OUT } // already revoked: fine
    Files.deleteIfExists(tokenFile)
    failure?.let { System.err.println("brdzai: signed out here, but couldn't revoke the sign-in on the server: ${it.message}") }
        ?: System.err.println("brdzai: signed out")
    if (System.getenv("BRDZAI_TOKEN") != null) System.err.println("brdzai: BRDZAI_TOKEN is still set in this shell")
    return if (failure == null) 0 else 1
}
