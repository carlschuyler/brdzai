package brdzai.core

import kotlin.test.Test
import kotlin.test.assertEquals

class TitlesTest {
    @Test fun `split year`() {
        assertEquals("\$ (Dollars)" to 1971, Titles.splitYear("\$ (Dollars) (1971)"))
        assertEquals("1 Giant Leap" to null, Titles.splitYear("1 Giant Leap"))
    }

    @Test fun `normalize folds accents, punctuation, articles`() {
        assertEquals("amelie", Titles.normalize("Amélie"))
        assertEquals(Titles.normalize("A Hard Days Night"), Titles.normalize("A Hard Day’s Night"))
        assertEquals("beast", Titles.normalize("The Beast"))
        assertEquals("rock and roll", Titles.normalize("Rock & Roll"))
        assertEquals("the", Titles.normalize("The"))
    }

    @Test fun `kind families`() {
        assertEquals(Kinds.family(Kinds.MOVIE), Kinds.family(Kinds.SERIES))
        assertEquals(setOf(Kinds.BOOK, Kinds.AUDIOBOOK), Kinds.family(Kinds.AUDIOBOOK))
    }

    @Test fun `title case`() {
        assertEquals("The Lord of the Rings", Titles.titleCase("the lord of the  rings"))
        assertEquals("Spider-Man: Into the Spider-Verse", Titles.titleCase("spider-man: into the spider-verse"))
        assertEquals("Star Wars: The Empire Strikes Back", Titles.titleCase("star wars: the empire strikes back"))
        assertEquals("What We Talk About", Titles.titleCase("what we talk about"))
        assertEquals("McQueen and iPhone", Titles.titleCase("McQueen and iPhone"))
    }
}
