package brdzai.cli

import org.jline.utils.AttributedString
import org.jline.utils.AttributedStyle

/**
 * Arrow-key list picker. The highlighted option's thumbnail (if any) is drawn
 * to the right of the list. Enter picks, a letter picks that option, a digit
 * 1..[actionCount] runs that card action instead, Esc/EOF leaves the list on
 * screen and picks nothing.
 *
 * Screen protocol: rows are redrawn in place; between redraws the cursor sits
 * at column 1 of the list's first row.
 */
class Picker(
    private val write: (String) -> Unit,
    /** Next input byte; waits at most [timeoutMs] (0 = forever). -2 = timed out, -1 = end of input. */
    private val readKey: (timeoutMs: Long) -> Int,
    private val toAnsi: (AttributedString) -> String,
    private val images: InlineImages?,
    private val width: Int,
    /** Screen rows; longer lists scroll within a window this tall (less a margin). */
    private val screenRows: Int = 24,
    /** Card actions shown above the list as [1], [2], …; their digits leave the list and pick the action. */
    private val actionCount: Int = 0,
    /** Where the highlighted option's thumbnail goes. */
    private val box: ImageBox = ImageBox.DEFAULT,
) {
    sealed interface Pick {
        /** An item; [index] counts items only. */
        data class Item(val index: Int) : Pick
        /** Card action [number], 1-based as shown. */
        data class Action(val number: Int) : Pick
    }

    sealed interface Row {
        data class Header(val text: String) : Row
        /** [index] counts items only (0 = the first option, letter a). */
        data class Item(val index: Int, val text: AttributedString) : Row
    }

    companion object {
        private const val ESC = "\u001b"
    }

    private enum class Key { UP, DOWN, ENTER, CANCEL, OTHER }

    /** Returns what was picked, or null. [thumbs] is indexed like the items. */
    fun pick(rows: List<Row>, thumbs: List<ByteArray?>): Pick? {
        val items = rows.filterIsInstance<Row.Item>()
        if (items.isEmpty()) return null
        val withImages = images != null && thumbs.any { it != null }
        val listCols = (if (withImages) width - box.cols - 4 else width - 1).coerceIn(20, 100)
        val visible = minOf(rows.size, (screenRows - 3).coerceAtLeast(box.rows))
        val height = maxOf(visible, if (withImages) box.rows else 0)
        val rowOf = items.associate { it.index to rows.indexOf(it) }
        var top = 0 // first row shown

        write("\r" + "\r\n".repeat(height - 1) + up(height - 1)) // reserve the region (scrolls if needed)
        var sel = 0
        fun draw(highlight: Boolean, image: Boolean) {
            // Keep the selected row (and its section header, when it fits) in the window.
            val r0 = rowOf.getValue(sel)
            if (r0 < top) top = if (r0 > 0 && rows[r0 - 1] is Row.Header) r0 - 1 else r0
            if (r0 >= top + visible) top = r0 - visible + 1
            val sb = StringBuilder("\r")
            for (r in 0 until height) {
                val row = if (r < visible) rows.getOrNull(top + r) else null
                val text = row?.let { line(it, if (highlight) sel else -1, listCols) } ?: ""
                val more = when {
                    r == 0 && top > 0 -> "  ↑ $top more"
                    r == visible - 1 && top + visible < rows.size -> "  ↓ ${rows.size - top - visible} more"
                    else -> ""
                }
                sb.append("$ESC[2K").append(text).append(if (more.isNotEmpty()) toAnsi(AttributedString(more, AttributedStyle.DEFAULT.faint())) else "")
                if (r < height - 1) sb.append("\r\n")
            }
            sb.append(up(height - 1)).append("\r")
            val thumb = thumbs.getOrNull(sel)
            if (image && images != null && thumb != null) sb.append("$ESC[${listCols + 4}G").append(images.draw(thumb, box.cols, box.rows)).append("\r")
            write(sb.toString())
        }

        draw(highlight = true, image = true)
        var result: Pick? = null
        loop@ while (true) {
            when (key()) {
                Key.UP -> sel = (sel - 1 + items.size) % items.size
                Key.DOWN -> sel = (sel + 1) % items.size
                Key.ENTER -> { result = Pick.Item(sel); break@loop }
                Key.CANCEL -> break@loop
                Key.OTHER -> {
                    val letter = lastChar - 'a'
                    val digit = lastChar - '0'
                    if (lastChar in 'a'..'z' && letter < items.size) { sel = letter; result = Pick.Item(sel); break@loop }
                    if (lastChar in '1'..'9' && digit <= actionCount) { result = Pick.Action(digit); break@loop }
                    continue@loop
                }
            }
            draw(highlight = true, image = true)
        }
        // Leave the list (no image); mark the pick, then move below the list.
        draw(highlight = result is Pick.Item, image = false)
        write((if (visible > 1) down(visible - 1) else "") + "\r\n")
        return result
    }

    private var lastChar = ' '

    private fun key(): Key {
        val c = readKey(0)
        lastChar = if (c >= 0) c.toChar() else ' '
        return when (c) {
            -1, 3, 4 -> Key.CANCEL // EOF, Ctrl-C, Ctrl-D
            13, 10 -> Key.ENTER
            27 -> {
                val n = readKey(50)
                if (n == '['.code || n == 'O'.code) when (readKey(50)) {
                    'A'.code -> Key.UP
                    'B'.code -> Key.DOWN
                    else -> Key.OTHER.also { lastChar = ' ' }
                } else Key.CANCEL // lone Esc
            }
            else -> Key.OTHER
        }
    }

    private fun line(row: Row, sel: Int, cols: Int): String = when (row) {
        is Row.Header -> toAnsi(AttributedString(row.text.take(cols), AttributedStyle.DEFAULT.italic().faint()))
        is Row.Item -> {
            val text = row.text.columnSubSequence(0, cols - 2)
            if (row.index == sel) "› " + toAnsi(AttributedString(text.toString(), AttributedStyle.INVERSE))
            else "  " + toAnsi(text)
        }
    }

    private fun up(n: Int) = if (n > 0) "$ESC[${n}A" else ""
    private fun down(n: Int) = if (n > 0) "$ESC[${n}B" else ""
}
