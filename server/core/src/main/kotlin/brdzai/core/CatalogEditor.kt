package brdzai.core

import brdzai.db.tables.references.EXTERNAL_ID
import brdzai.db.tables.references.IMAGE
import brdzai.db.tables.references.ITEM_LIST
import brdzai.db.tables.references.LIST_ITEM
import brdzai.db.tables.references.WORK
import org.jooq.DSLContext
import java.time.OffsetDateTime

/** Writes made from the chat (as opposed to bulk imports). */
class CatalogEditor(private val dsl: DSLContext) {
    data class NewWork(
        val kind: String,
        val title: String,
        val year: Int?,
        val originalTitle: String? = null,
        /** (source, value) pairs, e.g. ("imdb", "tt…"), ("tmdb", "movie/348"), ("isbn13", …). */
        val externalIds: List<Pair<String, String>> = emptyList(),
        val imageUrl: String? = null,
        val imageSource: String? = null,
    )

    /** Creates the work with its ids and image; returns its id. */
    fun create(w: NewWork): Long = dsl.transactionResult { cfg ->
        val tx = cfg.dsl()
        val id = tx.insertInto(WORK, WORK.KIND, WORK.TITLE, WORK.NORM_TITLE, WORK.ORIGINAL_TITLE, WORK.RELEASE_YEAR)
            .values(w.kind, w.title, Titles.normalize(w.title), w.originalTitle, w.year)
            .returningResult(WORK.ID).fetchOne()!!.value1()!!
        w.externalIds.distinct().forEach { (source, value) ->
            if (!tx.fetchExists(EXTERNAL_ID, EXTERNAL_ID.SOURCE.eq(source).and(EXTERNAL_ID.ID_VALUE.eq(value)))) {
                tx.insertInto(EXTERNAL_ID, EXTERNAL_ID.SOURCE, EXTERNAL_ID.ID_VALUE, EXTERNAL_ID.WORK_ID).values(source, value, id).execute()
            }
        }
        if (w.imageUrl != null) {
            tx.insertInto(IMAGE, IMAGE.WORK_ID, IMAGE.KIND, IMAGE.URL, IMAGE.SOURCE)
                .values(id, if (w.kind in Kinds.family(Kinds.BOOK)) "cover" else "poster", w.imageUrl, w.imageSource ?: "web").execute()
        }
        id
    }

    /** Adds the work to the list; false if it was already there. */
    fun addToList(workId: Long, slug: String, origin: String = "manual"): Boolean {
        val listId = dsl.select(ITEM_LIST.ID).from(ITEM_LIST).where(ITEM_LIST.SLUG.eq(slug)).fetchOne(ITEM_LIST.ID)
            ?: error("no list $slug")
        if (dsl.fetchExists(LIST_ITEM, LIST_ITEM.LIST_ID.eq(listId).and(LIST_ITEM.WORK_ID.eq(workId)))) return false
        dsl.insertInto(LIST_ITEM, LIST_ITEM.LIST_ID, LIST_ITEM.WORK_ID, LIST_ITEM.ORIGIN, LIST_ITEM.LAST_SEEN_AT)
            .values(listId, workId, origin, OffsetDateTime.now()).execute()
        return true
    }
}
