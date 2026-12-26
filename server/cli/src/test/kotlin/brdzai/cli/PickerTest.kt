package brdzai.cli

import org.jline.utils.AttributedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PickerTest {
    private val rows = listOf(
        Picker.Row.Header("Which one?"),
        Picker.Row.Item(0, AttributedString("a. Dune (1984)")),
        Picker.Row.Item(1, AttributedString("b. Dune (2021)")),
        Picker.Row.Header("Not in your catalog:"),
        Picker.Row.Item(2, AttributedString("c. Dune: Part Two (2024)")),
    )
    private val up = intArrayOf(27, '['.code, 'A'.code)
    private val down = intArrayOf(27, '['.code, 'B'.code)
    private val box = ImageBox(10, 7)

    private fun run(vararg keys: Int, images: InlineImages? = null, thumbs: List<ByteArray?> = emptyList(), actionCount: Int = 0): Pair<Picker.Pick?, String> {
        val out = StringBuilder()
        val queue = ArrayDeque(keys.toList())
        val picker = Picker({ out.append(it) }, { t -> queue.removeFirstOrNull() ?: if (t > 0) -2 else -1 }, { it.toString() }, images, 80, actionCount = actionCount, box = box)
        return picker.pick(rows, thumbs) to out.toString()
    }
    private fun item(i: Int) = Picker.Pick.Item(i)

    @Test fun `enter picks the first`() = assertEquals(item(0), run(13).first)
    @Test fun `down skips headers`() = assertEquals(item(2), run(*down, *down, 13).first)
    @Test fun `up wraps around`() = assertEquals(item(2), run(*up, 13).first)
    @Test fun `letter picks directly`() = assertEquals(item(1), run('b'.code).first)
    @Test fun `letters beyond the list are ignored`() = assertEquals(item(0), run('z'.code, 13).first)
    @Test fun `digit picks a card action`() = assertEquals(Picker.Pick.Action(2), run('2'.code, actionCount = 2).first)
    @Test fun `digits beyond the actions are ignored`() = assertEquals(item(0), run('3'.code, '0'.code, 13, actionCount = 2).first)
    @Test fun `esc, ctrl-c and eof pick nothing`() {
        assertNull(run(27).first); assertNull(run(3).first); assertNull(run().first)
    }

    @Test fun `highlight follows selection and is marked at the end`() {
        val (_, out) = run(*down, 13)
        assertTrue(out.contains("› b. Dune (2021)"), out)
        assertTrue(out.endsWith("\r\n")) // cursor ends below the list
    }

    @Test fun `thumbnail of the selected item drawn right of the list, removed at the end`() {
        val fake = object : InlineImages { override fun draw(bytes: ByteArray, cols: Int, rows: Int) = "<IMG${bytes[0]}>" }
        val (_, out) = run(*down, 13, images = fake, thumbs = listOf(byteArrayOf(1), byteArrayOf(2), null))
        assertEquals(listOf("<IMG1>", "<IMG2>"), Regex("<IMG\\d>").findAll(out).map { it.value }.toList())
        // Drawn at column listCols + 4, where listCols = 80 - 10 - 4.
        assertTrue(out.contains("\u001b[70G<IMG1>"), out)
        val last = out.substringAfterLast("<IMG2>")
        assertTrue("<IMG" !in last) // final redraw has no image
    }

    @Test fun `long lists scroll, keeping the selection visible`() {
        val long = listOf(Picker.Row.Header("Bond:")) + (0 until 20).map { Picker.Row.Item(it, AttributedString("${'a' + it}. Film $it")) }
        val out = StringBuilder()
        val keys = ArrayDeque((List(12) { down.toList() }.flatten() + 13))
        val picked = Picker({ out.append(it) }, { t -> keys.removeFirstOrNull() ?: if (t > 0) -2 else -1 }, { it.toString() }, null, 80, screenRows = 10, box = box)
            .pick(long, emptyList())
        assertEquals(item(12), picked)
        val text = out.toString()
        assertTrue(text.contains("› m. Film 12"), text)
        assertTrue(text.contains("↑ ") && text.contains("↓ "), "scroll indicators shown")
        // The window is 7 rows (10 screen rows minus a margin), never the whole list.
        val firstFrame = text.substringAfter("\u001b[6A").substringBefore("\u001b[6A")
        assertEquals(7, Regex("\u001b\\[2K").findAll(firstFrame).count())
    }
}
