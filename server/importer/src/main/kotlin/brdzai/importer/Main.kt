package brdzai.importer

import brdzai.core.Config
import brdzai.core.Database
import org.jooq.DSLContext
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.system.exitProcess

private const val USAGE = """usage:
  brdzai-import import [--only imdb,nas,amazon] [--nas-map FILE] [--amazon-map FILE] [--verbose]
      Import the catalog from morsor's troves: IMDb lists, NAS videos, Amazon video wish lists.
      --nas-map / --amazon-map (or BRDZAI_NAS_MAP / BRDZAI_AMAZON_MAP): which troves to read, in place of
      the built-in nas-categories.tsv / amazon-lists.tsv.
Env: BRDZAI_DATABASE_URL (JDBC, or postgres://USER:PASSWORD@HOST/DB), BRDZAI_DB_USER, BRDZAI_DB_PASSWORD,
     BRDZAI_MORSOR_URL (e.g. https://morsor.example.com), BRDZAI_MORSOR_TOKEN (a morsor API token, e.g. the one
     `brdzai login` saves in ~/.config/brdzai/token).
The server builds its search index from the catalog when it starts: restart it to search what was imported."""

fun main(args: Array<String>) {
    val cmd = args.firstOrNull() ?: usage()
    val opts = parseOpts(args.drop(1))
    if (cmd != "import") usage()
    val troves = MorsorTroves(requiredEnv("BRDZAI_MORSOR_URL"), requiredEnv("BRDZAI_MORSOR_TOKEN"))
    Config.dataSource().use { ds ->
        Database.migrate(ds)
        val dsl = Database.dsl(ds, Config.dialect())
        runImport(dsl, troves, opts)
    }
}

private fun runImport(dsl: DSLContext, troves: Troves, opts: Map<String, String>) {
    val only = opts["only"]?.split(',')?.toSet() ?: setOf("nas", "imdb", "amazon")
    val verbose = "verbose" in opts
    val nasMap = mapFile(opts, "nas-map", "BRDZAI_NAS_MAP")?.let { NasReader.loadMapping(it) } ?: NasReader.defaultMapping()
    val mapping = mapFile(opts, "amazon-map", "BRDZAI_AMAZON_MAP")?.let { AmazonReader.loadMapping(it) } ?: AmazonReader.defaultMapping()
    val writer = CatalogWriter(dsl)
    // IMDb first: its titles/years are authoritative, so NAS folder names match onto them.
    val readers = listOf(
        "imdb" to { ImdbReader.read(troves) },
        "nas" to { NasReader.read(troves, nasMap) },
        "amazon" to { AmazonReader.read(troves, mapping) },
    ).filter { it.first in only }
    for ((name, read) in readers) {
        System.err.print("$name: reading from morsor")
        val r = read()
        val s = writer.write(r.records) { done, total -> System.err.print("\r$name: $done/$total records written") }
        System.err.print("\r\u001b[K")
        println("$name: ${r.records.size} records -> ${s.created} new works, ${s.matched} matched, " +
            "${s.holdings} new holdings, ${s.files} files, ${s.listItems} new list items; ${r.skipped.size} skipped")
        if (verbose) r.skipped.forEach { println("  skipped: $it") }
    }
}

private fun parseOpts(args: List<String>): Map<String, String> {
    val m = mutableMapOf<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (!a.startsWith("--")) usage()
        val key = a.removePrefix("--")
        if (key == "verbose") { m[key] = "true"; i++ } else { m[key] = args.getOrNull(i + 1) ?: usage(); i += 2 }
    }
    return m
}

/** The text of the mapping file named by option [opt], else by environment variable [env]; null if neither is set. */
private fun mapFile(opts: Map<String, String>, opt: String, env: String): String? =
    (opts[opt] ?: System.getenv(env)?.takeIf { it.isNotBlank() })?.let { Path.of(it).readText() }

private fun requiredEnv(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: run {
        System.err.println("brdzai-import: set $name")
        exitProcess(2)
    }

private fun usage(): Nothing {
    System.err.println(USAGE)
    exitProcess(2)
}
