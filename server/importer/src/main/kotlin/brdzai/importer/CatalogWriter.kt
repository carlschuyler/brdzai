package brdzai.importer

import brdzai.core.Kinds
import brdzai.core.Titles
import brdzai.db.tables.references.EXTERNAL_ID
import brdzai.db.tables.references.HOLDING
import brdzai.db.tables.references.IMAGE
import brdzai.db.tables.references.ITEM_LIST
import brdzai.db.tables.references.LIST_ITEM
import brdzai.db.tables.references.MEDIA_FILE
import brdzai.db.tables.references.WORK
import org.jooq.DSLContext
import org.jooq.Query
import java.time.OffsetDateTime
import kotlin.math.abs

/**
 * Upserts [ImportRecord]s. Idempotent: a work is matched by external id, else by
 * normalized title (+ year) within the same kind family, never onto a work that has a
 * different id from a source in [WORK_ID_SOURCES] (two IMDb titles are two works). Select-then-write keeps
 * the SQL portable (no vendor upsert syntax).
 *
 * Built for a database across a network: each [write] loads what it matches against
 * once, matches in memory, and commits every [chunkSize] records in one transaction
 * of a few multi-row inserts plus one batch of the other statements. An interrupted
 * import keeps the chunks it committed; running it again carries on.
 */
class CatalogWriter(
    private val dsl: DSLContext,
    private val now: OffsetDateTime = OffsetDateTime.now(),
    private val chunkSize: Int = 500,
) {
    companion object {
        /** Sources whose ids identify a work (an Amazon ASIN identifies a product: an edition). */
        val WORK_ID_SOURCES = setOf("imdb")
    }

    data class Stats(var created: Int = 0, var matched: Int = 0, var holdings: Int = 0, var files: Int = 0, var listItems: Int = 0)

    /** A work as matched in memory; [id] is null until a new one is inserted. */
    private class WorkRow(var id: Long?, var kind: String, var title: String, var norm: String, var originalTitle: String?, var year: Int?)

    /** A holding; [id] is null until a new one is inserted. [files] set: replace its files with these. */
    private class HoldingRow(var id: Long?, val work: WorkRow, val source: String, val label: String) {
        var files: List<FileRec>? = null
    }

    private val listIds: Map<String, Long> by lazy {
        dsl.select(ITEM_LIST.SLUG, ITEM_LIST.ID).from(ITEM_LIST).fetch().associate { it.value1()!! to it.value2()!! }
    }

    fun write(records: List<ImportRecord>, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): Stats {
        val stats = Stats()
        val state = State.load(dsl)
        records.chunked(chunkSize).forEachIndexed { i, chunk ->
            val pending = Pending()
            chunk.forEach { match(it, state, pending, stats) }
            dsl.transaction { cfg -> flush(cfg.dsl(), pending, stats) }
            onProgress(minOf((i + 1) * chunkSize, records.size), records.size)
        }
        return stats
    }

    /** What's in the catalog, loaded once per [write] and kept up to date as records are matched. */
    private class State {
        val byNorm = HashMap<String, MutableList<WorkRow>>()
        val byExternalId = HashMap<Pair<String, String>, WorkRow>()
        /** Each work's ids from [WORK_ID_SOURCES], by source. */
        val workIds = HashMap<WorkRow, MutableMap<String, String>>()
        val holdings = HashMap<Triple<WorkRow, String, String>, HoldingRow>()
        val listItems = HashSet<Pair<Long, WorkRow>>()
        val images = HashSet<Pair<WorkRow, String>>()

        fun addId(source: String, value: String, w: WorkRow) {
            byExternalId[source to value] = w
            if (source in WORK_ID_SOURCES) workIds.getOrPut(w) { mutableMapOf() }.putIfAbsent(source, value)
        }

        fun index(w: WorkRow) { byNorm.getOrPut(w.norm) { mutableListOf() } += w }
        fun unindex(w: WorkRow) { byNorm[w.norm]?.remove(w) }

        companion object {
            fun load(dsl: DSLContext): State {
                val s = State()
                val byId = HashMap<Long, WorkRow>()
                dsl.select(WORK.ID, WORK.KIND, WORK.TITLE, WORK.NORM_TITLE, WORK.ORIGINAL_TITLE, WORK.RELEASE_YEAR).from(WORK).fetch().forEach {
                    val w = WorkRow(it.value1()!!, it.value2()!!, it.value3()!!, it.value4()!!, it.value5(), it.value6())
                    byId[w.id!!] = w; s.index(w)
                }
                dsl.select(EXTERNAL_ID.SOURCE, EXTERNAL_ID.ID_VALUE, EXTERNAL_ID.WORK_ID).from(EXTERNAL_ID).fetch().forEach {
                    byId[it.value3()]?.let { w -> s.addId(it.value1()!!, it.value2()!!, w) }
                }
                dsl.select(HOLDING.ID, HOLDING.WORK_ID, HOLDING.SOURCE, HOLDING.LABEL).from(HOLDING).fetch().forEach {
                    val w = byId[it.value2()] ?: return@forEach
                    val h = HoldingRow(it.value1()!!, w, it.value3()!!, it.value4().orEmpty())
                    s.holdings[Triple(w, h.source, h.label)] = h
                }
                dsl.select(LIST_ITEM.LIST_ID, LIST_ITEM.WORK_ID).from(LIST_ITEM).fetch().forEach {
                    byId[it.value2()]?.let { w -> s.listItems += it.value1()!! to w }
                }
                dsl.select(IMAGE.WORK_ID, IMAGE.URL).from(IMAGE).fetch().forEach {
                    byId[it.value1()]?.let { w -> s.images += w to it.value2()!! }
                }
                return s
            }
        }
    }

    /** One chunk's writes, made by [flush]. */
    private class Pending {
        val newWorks = mutableListOf<WorkRow>()
        /** Stored works changed by this chunk's records. */
        val changedWorks = LinkedHashSet<WorkRow>()
        val newExternalIds = mutableListOf<Triple<String, String, WorkRow>>()
        val newHoldings = mutableListOf<HoldingRow>()
        val seenHoldings = LinkedHashSet<HoldingRow>()
        val withFiles = LinkedHashSet<HoldingRow>()
        val newListItems = mutableListOf<Triple<Long, WorkRow, ListRec>>()
        val seenListItems = LinkedHashSet<Pair<Long, WorkRow>>()
        val newImages = mutableListOf<Pair<WorkRow, ImageRec>>()
    }

    private fun match(r: ImportRecord, s: State, p: Pending, stats: Stats) {
        val norm = Titles.normalize(r.title)
        val work = findWork(r, norm, s)?.also { stats.matched++; update(it, r, norm, s, p) }
            ?: WorkRow(null, r.kind, r.title, norm, r.originalTitle, r.year).also { s.index(it); p.newWorks += it; stats.created++ }

        r.externalIds.forEach { (source, value) ->
            if (source to value !in s.byExternalId) { s.addId(source, value, work); p.newExternalIds += Triple(source, value, work) }
        }
        r.holding?.let { h ->
            val key = Triple(work, h.source, h.label)
            val holding = s.holdings[key] ?: HoldingRow(null, work, h.source, h.label).also { s.holdings[key] = it; p.newHoldings += it; stats.holdings++ }
            if (holding.id != null) p.seenHoldings += holding
            // Files are a snapshot of the latest listing: replace them.
            if (h.files.isNotEmpty()) { holding.files = h.files; p.withFiles += holding }
        }
        r.list?.let { l ->
            val listId = listIds[l.slug] ?: error("unknown list ${l.slug}")
            if (s.listItems.add(listId to work)) { p.newListItems += Triple(listId, work, l); stats.listItems++ }
            else if (work.id != null) p.seenListItems += listId to work
        }
        r.image?.let { img -> if (s.images.add(work to img.url)) p.newImages += work to img }
    }

    private fun findWork(r: ImportRecord, norm: String, s: State): WorkRow? {
        for ((source, value) in r.externalIds) s.byExternalId[source to value]?.let { return it }
        val family = Kinds.family(r.kind)
        val ids = r.externalIds.filterKeys { it in WORK_ID_SOURCES }
        val candidates = s.byNorm[norm].orEmpty().filter { w ->
            w.kind in family && ids.none { (source, value) -> s.workIds[w]?.get(source).let { it != null && it != value } }
        }
        if (candidates.isEmpty()) return null
        if (r.year == null) return candidates.singleOrNull()
        candidates.firstOrNull { it.year == r.year }?.let { return it }
        // Release-year drift between sources (festival vs release): accept ±1 or unknown, if unambiguous.
        return candidates.filter { it.year == null || abs(it.year!! - r.year) <= 1 }.singleOrNull()
    }

    private fun update(w: WorkRow, r: ImportRecord, norm: String, s: State, p: Pending) {
        val before = listOf(w.kind, w.title, w.norm, w.originalTitle, w.year)
        if (r.authoritative) {
            if (w.norm != norm) { s.unindex(w); w.norm = norm; s.index(w) }
            w.title = r.title; w.kind = r.kind
            r.year?.let { w.year = it }
            r.originalTitle?.let { w.originalTitle = it }
        } else {
            if (w.year == null) w.year = r.year
            if (w.originalTitle == null) w.originalTitle = r.originalTitle
        }
        // A work not inserted yet is inserted with its final values.
        if (w.id != null && listOf(w.kind, w.title, w.norm, w.originalTitle, w.year) != before) p.changedWorks += w
    }

    private fun flush(dsl: DSLContext, p: Pending, stats: Stats) {
        insertWorks(dsl, p.newWorks)
        val batch = mutableListOf<Query>()
        p.seenHoldings.filter { it.id != null }.map { it.id!! }.takeIf { it.isNotEmpty() }?.let { ids ->
            batch += dsl.update(HOLDING).set(HOLDING.LAST_SEEN_AT, now).where(HOLDING.ID.`in`(ids))
        }
        p.seenListItems.groupBy({ it.first }, { it.second.id!! }).forEach { (listId, workIds) ->
            batch += dsl.update(LIST_ITEM).set(LIST_ITEM.LAST_SEEN_AT, now)
                .where(LIST_ITEM.LIST_ID.eq(listId).and(LIST_ITEM.WORK_ID.`in`(workIds)))
        }
        p.changedWorks.forEach { w ->
            batch += dsl.update(WORK).set(WORK.KIND, w.kind).set(WORK.TITLE, w.title).set(WORK.NORM_TITLE, w.norm)
                .set(WORK.ORIGINAL_TITLE, w.originalTitle).set(WORK.RELEASE_YEAR, w.year).set(WORK.UPDATED_AT, now)
                .where(WORK.ID.eq(w.id))
        }
        if (p.newExternalIds.isNotEmpty()) {
            batch += p.newExternalIds.fold(dsl.insertInto(EXTERNAL_ID, EXTERNAL_ID.SOURCE, EXTERNAL_ID.ID_VALUE, EXTERNAL_ID.WORK_ID)) { q, (source, value, w) ->
                q.values(source, value, w.id)
            }
        }
        if (p.newListItems.isNotEmpty()) {
            batch += p.newListItems.fold(dsl.insertInto(LIST_ITEM, LIST_ITEM.LIST_ID, LIST_ITEM.WORK_ID, LIST_ITEM.ADDED_AT, LIST_ITEM.LAST_SEEN_AT, LIST_ITEM.ORIGIN)) { q, (listId, w, l) ->
                q.values(listId, w.id, l.addedAt ?: now, now, l.origin)
            }
        }
        if (p.newImages.isNotEmpty()) {
            batch += p.newImages.fold(dsl.insertInto(IMAGE, IMAGE.WORK_ID, IMAGE.KIND, IMAGE.URL, IMAGE.SOURCE)) { q, (w, img) ->
                q.values(w.id, img.kind, img.url, img.source)
            }
        }
        if (batch.isNotEmpty()) dsl.batch(batch).execute()

        insertHoldings(dsl, p.newHoldings)
        val replaced = p.withFiles.mapNotNull { it.id }
        val files = p.withFiles.flatMap { h -> h.files.orEmpty().map { h.id!! to it } }
        val fileWrites = mutableListOf<Query>()
        if (replaced.isNotEmpty()) fileWrites += dsl.deleteFrom(MEDIA_FILE).where(MEDIA_FILE.HOLDING_ID.`in`(replaced))
        files.chunked(1000).forEach { part ->
            fileWrites += part.fold(dsl.insertInto(MEDIA_FILE, MEDIA_FILE.HOLDING_ID, MEDIA_FILE.REL_PATH, MEDIA_FILE.SIZE_BYTES, MEDIA_FILE.DURATION_S,
                MEDIA_FILE.WIDTH, MEDIA_FILE.HEIGHT, MEDIA_FILE.CODEC, MEDIA_FILE.SUBTITLES)) { q, (holdingId, f) ->
                q.values(holdingId, f.relPath, f.sizeBytes, f.durationS, f.width, f.height, f.codec,
                    f.subtitles.takeIf { it.isNotEmpty() }?.joinToString(","))
            }
        }
        if (fileWrites.isNotEmpty()) dsl.batch(fileWrites).execute()
        stats.files += files.size
        p.withFiles.forEach { it.files = null }
    }

    /** One multi-row insert; ids are matched back by the inserted values, not by the order rows come back. */
    private fun insertWorks(dsl: DSLContext, works: List<WorkRow>) {
        if (works.isEmpty()) return
        fun key(kind: String, title: String, norm: String, original: String?, year: Int?) = listOf(kind, title, norm, original, year)
        val returned = works.fold(dsl.insertInto(WORK, WORK.KIND, WORK.TITLE, WORK.NORM_TITLE, WORK.ORIGINAL_TITLE, WORK.RELEASE_YEAR)) { q, w ->
            q.values(w.kind, w.title, w.norm, w.originalTitle, w.year)
        }.returningResult(WORK.ID, WORK.KIND, WORK.TITLE, WORK.NORM_TITLE, WORK.ORIGINAL_TITLE, WORK.RELEASE_YEAR).fetch()
        val ids = returned.groupBy({ key(it.value2()!!, it.value3()!!, it.value4()!!, it.value5(), it.value6()) }, { it.value1()!! })
            .mapValues { ArrayDeque(it.value) }
        works.forEach { w -> w.id = ids[key(w.kind, w.title, w.norm, w.originalTitle, w.year)]?.removeFirstOrNull() ?: error("work insert: no id for ${w.title}") }
    }

    private fun insertHoldings(dsl: DSLContext, holdings: List<HoldingRow>) {
        if (holdings.isEmpty()) return
        val returned = holdings.fold(dsl.insertInto(HOLDING, HOLDING.WORK_ID, HOLDING.SOURCE, HOLDING.LABEL, HOLDING.LAST_SEEN_AT)) { q, h ->
            q.values(h.work.id, h.source, h.label, now)
        }.returningResult(HOLDING.ID, HOLDING.WORK_ID, HOLDING.SOURCE, HOLDING.LABEL).fetch()
        val ids = returned.associate { Triple(it.value2()!!, it.value3()!!, it.value4().orEmpty()) to it.value1()!! }
        holdings.forEach { h -> h.id = ids[Triple(h.work.id!!, h.source, h.label)] ?: error("holding insert: no id for ${h.label}") }
    }
}
