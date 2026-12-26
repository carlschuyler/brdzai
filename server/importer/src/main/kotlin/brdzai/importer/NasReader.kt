package brdzai.importer

import brdzai.core.Kinds
import brdzai.core.Titles
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * morsor's NAS video troves. A mapping names each trove, the label its holdings get, the kind of
 * its items and its folder beneath the NAS root (the server's media root): file paths are stored
 * relative to that root.
 */
object NasReader {
    data class Category(val trove: String, val label: String, val kind: String, val dir: String)

    fun loadMapping(text: String): List<Category> = text.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { line ->
            val p = line.split('\t')
            require(p.size == 4) { "nas category mapping: expected trove<TAB>label<TAB>kind<TAB>folder: $line" }
            Category(p[0], p[1], p[2], p[3])
        }

    fun defaultMapping(): List<Category> =
        loadMapping(NasReader::class.java.getResource("/nas-categories.tsv")!!.readText())

    private val OVER_ESCAPED = Regex("""\\+u([0-9a-fA-F]{4})""")
    const val MAX_PATH = 2000

    /** The NAS listings JSON-escape non-ASCII characters repeatedly ("8 ½" -> "8 \\\\…u00bd"); undo it. */
    fun unescape(s: String): String = OVER_ESCAPED.replace(s) { it.groupValues[1].toInt(16).toChar().toString() }

    fun read(troves: Troves, categories: List<Category> = defaultMapping()): ReadResult {
        val records = mutableListOf<ImportRecord>()
        val skipped = mutableListOf<String>()
        for (c in categories) {
            val doc = troves.get(c.trove) ?: run { skipped += "${c.trove}: missing"; null } ?: continue
            doc.titles().forEach { records += record(c, unescape(it), emptyList()) }
            doc.items().forEach { v ->
                val name = v.text("title")?.let(::unescape)
                if (name == null) { skipped += "${c.trove}: item without title"; return@forEach }
                val (ok, tooLong) = files(c, v).partition { it.relPath.length <= MAX_PATH }
                tooLong.forEach { skipped += "${c.trove}: path over $MAX_PATH chars: ${it.relPath.take(120)}…" }
                records += record(c, name, ok)
            }
        }
        return ReadResult(records, skipped)
    }

    private fun record(c: Category, name: String, files: List<FileRec>): ImportRecord {
        val (title, year) = Titles.splitYear(name)
        return ImportRecord(kind = c.kind, title = title, year = year, holding = HoldingRec("nas", c.label, files))
    }

    private fun files(c: Category, v: JsonObject): List<FileRec> {
        val subs = (v["subtitles"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        return (v["files"] as? JsonArray).orEmpty().map { fe ->
            val f = fe.jsonObject
            val res = f["resolution"] as? JsonObject
            FileRec(
                relPath = listOf(c.dir, unescape(f["source"]!!.jsonPrimitive.content)).filter { it.isNotEmpty() }.joinToString("/"),
                sizeBytes = f["size_bytes"]?.jsonPrimitive?.longOrNull,
                durationS = f["duration_seconds"]?.jsonPrimitive?.doubleOrNull?.toInt(),
                width = res?.get("width")?.jsonPrimitive?.intOrNull,
                height = res?.get("height")?.jsonPrimitive?.intOrNull,
                codec = f["encoding"]?.jsonPrimitive?.contentOrNull,
                subtitles = subs,
            )
        }
    }
}
