package brdzai.importer

import brdzai.core.Kinds
import brdzai.core.Titles
import org.jooq.DSLContext

/**
 * A demo morsor's canned troves: films owned on disc or bought to stream (each with where it is, and no files),
 * and IMDb lists of which one is the watchlist.
 */
object DemoReader {
    /** An owned-films trove, and how its holdings show (e.g. "DVD (Shelf A1)"). */
    data class Owned(val trove: String, val source: String)

    val OWNED = listOf(Owned("demo-dvds", "DVD"), Owned("demo-blurays", "Blu-ray"), Owned("demo-streaming", "Streaming"))
    const val WATCHLIST_TROVE = "imdb-demo-watchlist"

    fun read(troves: Troves): ReadResult {
        val records = mutableListOf<ImportRecord>()
        val skipped = mutableListOf<String>()
        for (o in OWNED) {
            val doc = troves.get(o.trove) ?: run { skipped += "${o.trove}: missing"; null } ?: continue
            doc.items().forEach { v ->
                val name = v.text("title") ?: run { skipped += "${o.trove}: item without title"; return@forEach }
                val (title, year) = Titles.splitYear(name)
                records += ImportRecord(
                    kind = Kinds.MOVIE,
                    title = title,
                    year = year ?: v.text("year")?.toIntOrNull(),
                    externalIds = v.text("imdbId")?.let { mapOf("imdb" to it) }.orEmpty(),
                    holding = HoldingRec(o.source, v.text("location").orEmpty()),
                )
            }
        }
        return ReadResult(records, skipped)
    }

    /** Imports a demo morsor's troves: IMDb lists first (their titles are authoritative), then what's owned. */
    fun import(dsl: DSLContext, troves: Troves): String {
        val writer = CatalogWriter(dsl)
        return listOf("imdb" to ImdbReader.read(troves, WATCHLIST_TROVE), "owned" to read(troves))
            .joinToString("; ") { (name, r) ->
                val s = writer.write(r.records) { _, _ -> }
                "$name: ${r.records.size} records, ${s.created} new works, ${s.holdings} holdings, ${r.skipped.size} skipped"
            }
    }
}
