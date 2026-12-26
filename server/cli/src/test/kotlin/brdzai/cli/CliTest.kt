package brdzai.cli

import brdzai.wire.ActionRef
import brdzai.wire.CardPart
import brdzai.wire.ChoicesPart
import kotlin.test.Test
import kotlin.test.assertEquals

class CliTest {
    @Test fun `sse events, multi-line data, comments`() {
        val got = mutableListOf<Pair<String, String>>()
        val p = SseParser { e, d -> got += e to d }
        listOf("event: part", "data: {\"a\":", "data: 1}", "", ": keepalive", "event: done", "data: {}", "").forEach(p::line)
        assertEquals(listOf("part" to "{\"a\":\n1}", "done" to "{}"), got)
    }

    @Test fun `summary is wrapped under the heading`() {
        val c = CardPart("tmdb:movie:348", "movie", "Alien", 1979, summary = List(30) { "word" }.joinToString(" "))
        val lines = Renderer().render(c).map { it.toString() }
        assertEquals("Alien (1979)  movie", lines[0])
        // 14 words (69 chars) per line, indented by two: 14 + 14 + 2 words.
        assertEquals(listOf(71, 71, 11), lines.drop(1).map { it.length })
    }

    @Test fun `card and choices render with letters and numbers`() {
        val r = Renderer()
        val card = CardPart("1", "movie", "The Beast", 2023, subtitle = "La bête",
            facts = mapOf("Files" to "2h 26m"), notes = listOf("You have it: NAS"),
            actions = listOf(ActionRef("open-imdb", "IMDb", url = "https://imdb")))
        assertEquals(listOf("The Beast (2023)  movie", "  La bête", "  Files: 2h 26m", "  ✓ You have it: NAS", "  [1] IMDb   "),
            r.render(card).map { it.toString() })
        val choices = ChoicesPart("Which one?", listOf(
            CardPart("2", "movie", "Dune", 1984, actions = listOf(ActionRef("show:2", "Show", isDefault = true))),
            CardPart("3", "movie", "Dune", 2021, notes = listOf("On your Vids wish list"), actions = listOf(ActionRef("show:3", "Show", isDefault = true))),
        ))
        assertEquals(listOf("Which one?", "  a. Dune (1984)", "  b. Dune (2021)  — On your Vids wish list"), r.render(choices).map { it.toString() })
        assertEquals(listOf("show:2", "show:3"), r.choices.map { it.id })
        assertEquals("https://imdb", r.actions.single().url)
    }
}

class InlineImagesTest {
    @Test fun `image box from env, defaults for missing or bad values`() {
        assertEquals(ImageBox.DEFAULT, ImageBox.fromEnv(emptyMap()))
        assertEquals(ImageBox(20, 14), ImageBox.fromEnv(mapOf("BRDZAI_IMAGE_COLS" to "20", "BRDZAI_IMAGE_ROWS" to "14")))
        assertEquals(ImageBox(ImageBox.DEFAULT.cols, 9), ImageBox.fromEnv(mapOf("BRDZAI_IMAGE_COLS" to "wide", "BRDZAI_IMAGE_ROWS" to "9")))
        assertEquals(ImageBox.DEFAULT, ImageBox.fromEnv(mapOf("BRDZAI_IMAGE_COLS" to "0", "BRDZAI_IMAGE_ROWS" to "-3")))
    }

    @Test fun `detects iTerm2 3_5+, honors off and tmux`() {
        assertEquals(ITerm2, InlineImages.detect(mapOf("TERM_PROGRAM" to "iTerm.app", "TERM_PROGRAM_VERSION" to "3.7.9")))
        assertEquals(ITerm2, InlineImages.detect(mapOf("LC_TERMINAL" to "iTerm2", "LC_TERMINAL_VERSION" to "3.5.0beta2")))
        assertEquals(null, InlineImages.detect(mapOf("TERM_PROGRAM" to "iTerm.app", "TERM_PROGRAM_VERSION" to "3.4.23")))
        assertEquals(null, InlineImages.detect(mapOf("TERM_PROGRAM" to "iTerm.app", "TERM_PROGRAM_VERSION" to "3.7.9", "BRDZAI_IMAGES" to "off")))
        assertEquals(null, InlineImages.detect(mapOf("TERM_PROGRAM" to "iTerm.app", "TERM_PROGRAM_VERSION" to "3.7.9", "TMUX" to "/x")))
        assertEquals(null, InlineImages.detect(mapOf("TERM_PROGRAM" to "Apple_Terminal", "TERM_PROGRAM_VERSION" to "455")))
    }

    @Test fun `iTerm2 escape`() {
        assertEquals("\u001b7\u001b]1337;File=inline=1;size=3;width=10;height=7;preserveAspectRatio=1;doNotMoveCursor=1:AQID\u0007\u001b8",
            ITerm2.draw(byteArrayOf(1, 2, 3), 10, 7))
    }

    @Test fun `text beside image, padded to its height`() {
        val out = SideBySide.lines("IMG", listOf("Title", "  facts"), cols = 4, rows = 4)
        assertEquals(listOf("\n\n\n\n\u001b[4AIMG\u001b[6CTitle", "\u001b[6C  facts", "", ""), out)
    }

    @Test fun `no image keeps text aligned`() {
        assertEquals(listOf("\u001b[6Ca. Dune"), SideBySide.lines(null, listOf("a. Dune"), cols = 4, rows = 2))
    }
}
