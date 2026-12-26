package brdzai.core

import brdzai.db.tables.references.EXTERNAL_ID
import brdzai.db.tables.references.HOLDING
import brdzai.db.tables.references.IMAGE
import brdzai.db.tables.references.ITEM_LIST
import brdzai.db.tables.references.LIST_ITEM
import brdzai.db.tables.references.MEDIA_FILE
import brdzai.db.tables.references.WORK
import org.jooq.DSLContext
import org.jooq.impl.DSL

data class WorkDetails(
    val id: Long,
    val kind: String,
    val title: String,
    val originalTitle: String?,
    val year: Int?,
    val externalIds: Map<String, String>,
    val holdings: List<HoldingInfo>,
    val lists: List<ListInfo>,
    val imageUrl: String?,
)

data class HoldingInfo(val source: String, val label: String?, val files: List<FileInfo>)

data class FileInfo(
    val id: Long,
    val relPath: String,
    val sizeBytes: Long?,
    val durationS: Int?,
    val width: Int?,
    val height: Int?,
    val codec: String?,
    val subtitles: List<String>,
)

data class ListInfo(val slug: String, val name: String)

/** Read side of the catalog. */
class Catalog(private val dsl: DSLContext) {
    fun findByExternalId(source: String, value: String): Long? =
        dsl.select(EXTERNAL_ID.WORK_ID).from(EXTERNAL_ID)
            .where(EXTERNAL_ID.SOURCE.eq(source).and(EXTERNAL_ID.ID_VALUE.eq(value)))
            .fetchOne(EXTERNAL_ID.WORK_ID)

    /** A work having any of [values] for [source] (e.g. one of an edition list's ISBNs). */
    fun findByAnyExternalId(source: String, values: Collection<String>): Long? =
        if (values.isEmpty()) null else dsl.select(EXTERNAL_ID.WORK_ID).from(EXTERNAL_ID)
            .where(EXTERNAL_ID.SOURCE.eq(source).and(EXTERNAL_ID.ID_VALUE.`in`(values))).limit(1).fetchOne(EXTERNAL_ID.WORK_ID)

    fun details(id: Long): WorkDetails? = details(listOf(id))[id]

    /**
     * The work a title + year most likely refers to, within [kind]'s family. Also accepts catalog
     * titles that end with it ("James Bond 007 - Goldfinger" for "Goldfinger"), since folder names
     * often carry a series prefix. Exact titles win, then works you hold. Titles under 4 characters
     * must match exactly.
     */
    fun matchTitle(title: String, year: Int, kind: String): Long? {
        val norm = Titles.normalize(title)
        if (norm.isEmpty()) return null
        // Normalized titles are [a-z0-9 ] only, so they're safe inside LIKE.
        val titleCond = if (norm.length < 4) WORK.NORM_TITLE.eq(norm) else WORK.NORM_TITLE.eq(norm).or(WORK.NORM_TITLE.like("% $norm"))
        val held = DSL.field(DSL.exists(DSL.selectOne().from(HOLDING).where(HOLDING.WORK_ID.eq(WORK.ID))))
        return dsl.select(WORK.ID, WORK.NORM_TITLE, held).from(WORK)
            .where(titleCond.and(WORK.RELEASE_YEAR.eq(year)).and(WORK.KIND.`in`(Kinds.family(kind))))
            .fetch()
            .sortedWith(compareBy({ it.value2() != norm }, { it.value3() != true }, { it.value1() }))
            .firstOrNull()?.value1()
    }

    /** The one work with this title (any spelling that normalizes the same) and year, in [kind]'s family; null if none or ambiguous. */
    fun findByTitle(title: String, year: Int?, kind: String): Long? {
        var cond = WORK.NORM_TITLE.eq(Titles.normalize(title)).and(WORK.KIND.`in`(Kinds.family(kind)))
        if (year != null) cond = cond.and(WORK.RELEASE_YEAR.eq(year))
        return dsl.select(WORK.ID).from(WORK).where(cond).limit(2).fetch(WORK.ID).singleOrNull()
    }

    /** A media file and the title of the work it belongs to. */
    fun file(fileId: Long): Pair<FileInfo, String>? {
        val r = dsl.select(MEDIA_FILE.asterisk(), WORK.TITLE).from(MEDIA_FILE)
            .join(HOLDING).on(HOLDING.ID.eq(MEDIA_FILE.HOLDING_ID))
            .join(WORK).on(WORK.ID.eq(HOLDING.WORK_ID))
            .where(MEDIA_FILE.ID.eq(fileId)).fetchOne() ?: return null
        val f = r.into(MEDIA_FILE)
        return FileInfo(f.id!!, f.relPath!!, f.sizeBytes, f.durationS, f.width, f.height, f.codec,
            f.subtitles?.split(',')?.filter { it.isNotBlank() }.orEmpty()) to r.get(WORK.TITLE)!!
    }

    /** List names by slug. */
    fun listNames(): Map<String, String> =
        dsl.select(ITEM_LIST.SLUG, ITEM_LIST.NAME).from(ITEM_LIST).fetch().associate { it.value1()!! to it.value2()!! }

    /** The work's first image URL (as stored, e.g. an Amazon image), if any. */
    fun imageUrl(workId: Long): String? =
        dsl.select(IMAGE.URL).from(IMAGE).where(IMAGE.WORK_ID.eq(workId)).orderBy(IMAGE.ID).limit(1).fetchOne(IMAGE.URL)

    /** Details for [ids], keyed by id (missing ids are absent). */
    fun details(ids: Collection<Long>): Map<Long, WorkDetails> {
        if (ids.isEmpty()) return emptyMap()
        val ext = dsl.select(EXTERNAL_ID.WORK_ID, EXTERNAL_ID.SOURCE, EXTERNAL_ID.ID_VALUE).from(EXTERNAL_ID)
            .where(EXTERNAL_ID.WORK_ID.`in`(ids)).fetch()
            .groupBy({ it.value1()!! }, { it.value2()!! to it.value3()!! })
        val holdings = dsl.select(HOLDING.ID, HOLDING.WORK_ID, HOLDING.SOURCE, HOLDING.LABEL).from(HOLDING)
            .where(HOLDING.WORK_ID.`in`(ids)).orderBy(HOLDING.ID).fetch()
        val files = if (holdings.isEmpty()) emptyMap() else
            dsl.selectFrom(MEDIA_FILE).where(MEDIA_FILE.HOLDING_ID.`in`(holdings.map { it.value1() }))
                .orderBy(MEDIA_FILE.ID).fetch().groupBy { it.holdingId!! }
        val holdingsByWork = holdings.groupBy({ it.value2()!! }, { h ->
            HoldingInfo(h.value3()!!, h.value4(), files[h.value1()].orEmpty().map { f ->
                FileInfo(f.id!!, f.relPath!!, f.sizeBytes, f.durationS, f.width, f.height, f.codec,
                    f.subtitles?.split(',')?.filter { it.isNotBlank() }.orEmpty())
            })
        })
        val lists = dsl.select(LIST_ITEM.WORK_ID, ITEM_LIST.SLUG, ITEM_LIST.NAME).from(LIST_ITEM)
            .join(ITEM_LIST).on(ITEM_LIST.ID.eq(LIST_ITEM.LIST_ID))
            .where(LIST_ITEM.WORK_ID.`in`(ids)).fetch()
            .groupBy({ it.value1()!! }, { ListInfo(it.value2()!!, it.value3()!!) })
        val images = dsl.select(IMAGE.WORK_ID, IMAGE.URL).from(IMAGE)
            .where(IMAGE.WORK_ID.`in`(ids)).orderBy(IMAGE.ID).fetch()
            .groupBy({ it.value1()!! }, { it.value2()!! })
        return dsl.selectFrom(WORK).where(WORK.ID.`in`(ids)).fetch().associate { w ->
            val id = w.id!!
            id to WorkDetails(
                id = id, kind = w.kind!!, title = w.title!!, originalTitle = w.originalTitle, year = w.releaseYear,
                externalIds = ext[id].orEmpty().toMap(),
                holdings = holdingsByWork[id].orEmpty(),
                lists = lists[id].orEmpty(),
                imageUrl = images[id]?.firstOrNull(),
            )
        }
    }
}
