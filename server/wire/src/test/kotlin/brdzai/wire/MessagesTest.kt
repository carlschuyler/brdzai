package brdzai.wire

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MessagesTest {
    private val json = Json { encodeDefaults = false }

    @Test
    fun `parts carry a type discriminator and round-trip`() {
        val parts: List<MessagePart> = listOf(
            TextPart("hi"),
            CardPart(workId = "w1", kind = "movie", title = "The Beast", year = 2023,
                actions = listOf(ActionRef("a1", "Play", isDefault = true))),
        )
        val s = json.encodeToString(parts)
        assertTrue(s.contains("\"type\":\"text\"") && s.contains("\"type\":\"card\""), s)
        assertEquals(parts, json.decodeFromString<List<MessagePart>>(s))
    }
}
