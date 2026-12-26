package brdzai.core

import brdzai.db.tables.references.EXTERNAL_ID
import brdzai.db.tables.references.HOLDING
import brdzai.db.tables.references.ITEM_LIST
import brdzai.db.tables.references.LIST_ITEM
import brdzai.db.tables.references.WORK
import brdzai.search.Doc
import org.jooq.DSLContext

/** Builds search [Doc]s from the catalog tables (the index is always derivable from these). */
object CatalogDocs {
    fun all(dsl: DSLContext): Sequence<Doc> = build(dsl, null)

    /** Docs for just these works (to update the index after an edit). */
    fun forIds(dsl: DSLContext, ids: Collection<Long>): List<Doc> = if (ids.isEmpty()) emptyList() else build(dsl, ids).toList()

    private fun build(dsl: DSLContext, ids: Collection<Long>?): Sequence<Doc> {
        fun cond(f: org.jooq.Field<Long?>) = if (ids == null) org.jooq.impl.DSL.noCondition() else f.`in`(ids)
        val ext = dsl.select(EXTERNAL_ID.WORK_ID, EXTERNAL_ID.SOURCE, EXTERNAL_ID.ID_VALUE).from(EXTERNAL_ID)
            .where(cond(EXTERNAL_ID.WORK_ID)).fetch().groupBy({ it.value1()!! }, { "${it.value2()}:${it.value3()}" })
        val held = dsl.selectDistinct(HOLDING.WORK_ID, HOLDING.SOURCE).from(HOLDING)
            .where(cond(HOLDING.WORK_ID)).fetch().groupBy({ it.value1()!! }, { it.value2()!! })
        val lists = dsl.select(LIST_ITEM.WORK_ID, ITEM_LIST.SLUG).from(LIST_ITEM)
            .join(ITEM_LIST).on(ITEM_LIST.ID.eq(LIST_ITEM.LIST_ID))
            .where(cond(LIST_ITEM.WORK_ID)).fetch().groupBy({ it.value1()!! }, { it.value2()!! })
        return dsl.select(WORK.ID, WORK.KIND, WORK.TITLE, WORK.ORIGINAL_TITLE, WORK.RELEASE_YEAR).from(WORK)
            .where(cond(WORK.ID)).fetch().asSequence().map { r ->
                val id = r.value1()!!
                Doc(
                    id = id.toString(),
                    kind = r.value2()!!,
                    titles = listOfNotNull(r.value3(), r.value4()?.takeIf { it != r.value3() }),
                    year = r.value5(),
                    externalIds = ext[id].orEmpty(),
                    holdingSources = held[id].orEmpty(),
                    lists = lists[id].orEmpty(),
                )
            }
    }
}
