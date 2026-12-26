package brdzai.cli

import java.util.Base64

/** A terminal's inline-image protocol. */
interface InlineImages {
    /** Escape sequence drawing [bytes] in a box of [cols] x [rows] cells, leaving the cursor where it was. */
    fun draw(bytes: ByteArray, cols: Int, rows: Int): String

    companion object {
        /** Picks a protocol from the environment; null = images off. BRDZAI_IMAGES=off disables. */
        fun detect(env: Map<String, String> = System.getenv()): InlineImages? {
            if (env["BRDZAI_IMAGES"] == "off") return null
            if (env.containsKey("TMUX")) return null // needs passthrough wrapping; not supported yet
            val iterm = env["TERM_PROGRAM"] == "iTerm.app" || env["LC_TERMINAL"] == "iTerm2"
            if (!iterm) return null
            val version = env["TERM_PROGRAM_VERSION"] ?: env["LC_TERMINAL_VERSION"] ?: return null
            return if (atLeast(version, 3, 5)) ITerm2 else null // doNotMoveCursor arrived in 3.5
        }

        private fun atLeast(v: String, major: Int, minor: Int): Boolean {
            val p = v.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val (ma, mi) = p.getOrElse(0) { 0 } to p.getOrElse(1) { 0 }
            return ma > major || (ma == major && mi >= minor)
        }
    }
}

/**
 * iTerm2's OSC 1337 File protocol. iTerm2 moves the cursor below the image
 * (doNotMoveCursor isn't reliably honored), so the cursor is saved before and
 * restored after (DECSC/DECRC): callers can rely on it staying put.
 */
object ITerm2 : InlineImages {
    override fun draw(bytes: ByteArray, cols: Int, rows: Int): String {
        val b64 = Base64.getEncoder().encodeToString(bytes)
        return "\u001b7\u001b]1337;File=inline=1;size=${bytes.size};width=$cols;height=$rows;preserveAspectRatio=1;doNotMoveCursor=1:$b64\u0007\u001b8"
    }
}

/** The on-screen box an image is drawn in, in terminal cells. */
data class ImageBox(val cols: Int, val rows: Int) {
    companion object {
        val DEFAULT = ImageBox(19, 13)

        /** BRDZAI_IMAGE_COLS / BRDZAI_IMAGE_ROWS, each falling back to [DEFAULT]'s. */
        fun fromEnv(env: Map<String, String> = System.getenv()) = ImageBox(
            env["BRDZAI_IMAGE_COLS"]?.toIntOrNull()?.takeIf { it in 1..200 } ?: DEFAULT.cols,
            env["BRDZAI_IMAGE_ROWS"]?.toIntOrNull()?.takeIf { it in 1..100 } ?: DEFAULT.rows,
        )
    }
}

/**
 * Lays out an image to the left of text lines: reserve its rows, draw it
 * (cursor stays put), print each line shifted right past it, then pad to the
 * image's height.
 */
object SideBySide {
    fun lines(image: String?, text: List<String>, cols: Int = ImageBox.DEFAULT.cols, rows: Int = ImageBox.DEFAULT.rows): List<String> {
        if (image == null) return text.map { "\u001b[${cols + 2}C$it" } // keep alignment with neighbours that have one
        val shift = "\u001b[${cols + 2}C"
        val out = mutableListOf<String>()
        // Reserve the image's rows first (scrolls if at the bottom), then return to the top of them.
        val reserve = "\n".repeat(rows) + "\u001b[${rows}A"
        out += reserve + image + shift + (text.firstOrNull() ?: "")
        text.drop(1).forEach { out += shift + it }
        repeat((rows - text.size).coerceAtLeast(0)) { out += "" }
        return out
    }
}
