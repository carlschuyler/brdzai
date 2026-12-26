package brdzai.cli

import brdzai.wire.ActionRef
import brdzai.wire.CardPart
import brdzai.wire.ChoicesPart
import brdzai.wire.MediaPart
import brdzai.wire.MessagePart
import brdzai.wire.TextPart
import org.jline.utils.AttributedString
import org.jline.utils.AttributedStringBuilder
import org.jline.utils.AttributedStyle

/**
 * Renders reply parts as terminal lines. Choices get letters (a, b, …) and
 * card actions get numbers ([1], [2], …); [choices] and [actions] map them
 * back so the REPL can act on what the user types.
 */
class Renderer {
    val choices = mutableListOf<ActionRef>()
    val actions = mutableListOf<ActionRef>()

    fun reset() { choices.clear(); actions.clear() }

    fun render(part: MessagePart): List<AttributedString> = when (part) {
        is TextPart -> part.text.lines().map { AttributedString(it) }
        is CardPart -> card(part)
        is ChoicesPart -> buildList {
            add(AttributedString(part.prompt, AttributedStyle.DEFAULT.italic()))
            part.options.forEach { o ->
                val letter = 'a' + choices.size
                o.actions.firstOrNull { it.isDefault } ?.let { choices += it }
                add(AttributedStringBuilder().append("  $letter. ", AttributedStyle.BOLD).append(heading(o))
                    .append(o.notes.firstOrNull()?.let { "  — $it" } ?: "", AttributedStyle.DEFAULT.faint()).toAttributedString())
            }
        }
        is MediaPart -> listOf(AttributedString("▶ ${part.title}  ${part.streamUrl}"))
    }

    private fun card(c: CardPart): List<AttributedString> = buildList {
        add(AttributedStringBuilder().append(heading(c), AttributedStyle.BOLD)
            .append("  ${c.kind}", AttributedStyle.DEFAULT.faint()).toAttributedString())
        c.subtitle?.let { add(AttributedString("  $it", AttributedStyle.DEFAULT.italic())) }
        c.summary?.let { wrap(it, 72).take(5).forEach { l -> add(AttributedString("  $l")) } }
        c.facts.forEach { (k, v) -> add(AttributedStringBuilder().append("  $k: ", AttributedStyle.DEFAULT.faint()).append(v).toAttributedString()) }
        c.notes.forEach { add(AttributedString("  ✓ $it", AttributedStyle.DEFAULT.foreground(AttributedStyle.GREEN))) }
        if (c.actions.isNotEmpty()) {
            val b = AttributedStringBuilder().append("  ")
            c.actions.forEach { a ->
                actions += a
                b.append("[${actions.size}] ", AttributedStyle.BOLD).append(a.label).append("   ")
            }
            add(b.toAttributedString())
        }
    }

    private fun wrap(text: String, width: Int): List<String> {
        val lines = mutableListOf<String>()
        var cur = StringBuilder()
        text.split(Regex("\\s+")).filter { it.isNotEmpty() }.forEach { w ->
            if (cur.isNotEmpty() && cur.length + 1 + w.length > width) { lines += cur.toString(); cur = StringBuilder() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(w)
        }
        if (cur.isNotEmpty()) lines += cur.toString()
        return lines
    }

    private fun heading(c: CardPart) = c.title + (c.year?.let { " ($it)" } ?: "")
}
