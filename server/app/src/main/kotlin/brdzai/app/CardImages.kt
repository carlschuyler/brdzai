package brdzai.app

import brdzai.sources.ImageSizes
import brdzai.wire.CardPart
import brdzai.wire.ChoicesPart
import brdzai.wire.MessagePart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.slf4j.LoggerFactory

/**
 * Card images before a reply goes out. Clients load images straight from
 * their CDN; the server only supplies the URLs.
 */
class CardImages(
    /** A catalog work's image URL (stored, or looked up as a poster/cover); null if none. */
    private val lookup: (Long) -> String?,
    private val parallelism: Int = 8,
) {
    /** Gives catalog cards that have no image one looked up, several at a time. */
    suspend fun resolve(parts: List<MessagePart>): List<MessagePart> = coroutineScope {
        val ids = parts.flatMap(::cards).filter { it.imageUrl == null }.mapNotNull { it.workId.toLongOrNull() }.distinct()
        if (ids.isEmpty()) return@coroutineScope parts
        val permits = Semaphore(parallelism)
        val found = ids.map { id ->
            async(Dispatchers.IO) {
                permits.withPermit {
                    id to runCatching { lookup(id) }.onFailure { log.warn("image lookup for work {} failed", id, it) }.getOrNull()
                }
            }
        }.awaitAll().toMap()
        parts.map { p -> mapCards(p) { c -> if (c.imageUrl != null) c else c.copy(imageUrl = c.workId.toLongOrNull()?.let(found::get)) } }
    }

    companion object {
        private val log = LoggerFactory.getLogger(CardImages::class.java)

        /** Sets each card's thumbUrl: its image at [px] on the longest side. */
        fun sized(parts: List<MessagePart>, px: Int): List<MessagePart> =
            parts.map { p -> mapCards(p) { c -> c.copy(thumbUrl = c.imageUrl?.let { ImageSizes.sized(it, px) }) } }

        private fun cards(p: MessagePart): List<CardPart> = when (p) {
            is CardPart -> listOf(p)
            is ChoicesPart -> p.options
            else -> emptyList()
        }

        private fun mapCards(p: MessagePart, f: (CardPart) -> CardPart): MessagePart = when (p) {
            is CardPart -> f(p)
            is ChoicesPart -> p.copy(options = p.options.map(f))
            else -> p
        }
    }
}
