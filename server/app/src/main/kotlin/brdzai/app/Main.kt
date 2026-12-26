package brdzai.app

import brdzai.assist.Assistant
import brdzai.core.Catalog
import brdzai.core.CatalogDocs
import brdzai.core.CatalogEditor
import brdzai.core.Config
import brdzai.core.Database
import brdzai.core.SourceCache
import brdzai.sources.OpenLibrary
import brdzai.sources.OpenLibrarySource
import brdzai.sources.MorsorAccounts
import brdzai.sources.MorsorWishlists
import brdzai.sources.Posters
import brdzai.sources.RemoteWishlist
import brdzai.sources.TmdbSource
import brdzai.sources.Tmdb
import brdzai.search.LuceneSearchIndex
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlin.system.exitProcess

private const val USAGE = """usage:
  brdzai-server                         run the server (port: BRDZAI_PORT, default 8080)
Env: BRDZAI_DATABASE_URL (JDBC, or postgres://USER:PASSWORD@HOST/DB), BRDZAI_DB_USER, BRDZAI_DB_PASSWORD,
     BRDZAI_TMDB_KEY (TMDB v3 API key or v4 read token; enables posters and online search),
     BRDZAI_MEDIA_ROOT (where the NAS share is mounted, e.g. /Volumes/media; enables play/download),
     BRDZAI_MEDIA_SECRET (optional; keeps play/download links valid across restarts),
     BRDZAI_MORSOR_URL (required to run: morsor signs users in, and each user's vids wish list lives there),
     BRDZAI_MORSOR_VIDS_WISHLIST_TROVE_ID (required to run: the id of the morsor dynamic trove holding the vids wish list),
     BRDZAI_WEB_ROOT (optional: the built web page's folder, served at /),
     BRDZAI_DEMO (true: a demo in front of a demo morsor; its catalog is imported from it at each start, into an
     in-memory database unless BRDZAI_DATABASE_URL is set; guests only, read-only)."""

private const val DEMO_VIDS_WISHLIST = "demo-vids-wish-list"
private const val DEMO_REFUSAL = "Not available in the demo, sorry!"

/** A demo's catalog: imported from its morsor, waiting up to [waitMinutes] for it (a free demo may be asleep). */
private fun demoImport(dsl: org.jooq.DSLContext, morsorUrl: String, waitMinutes: Long = 5) {
    val troves = brdzai.importer.MorsorTroves(morsorUrl, token = null)
    val deadline = System.nanoTime() + java.time.Duration.ofMinutes(waitMinutes).toNanos()
    while (true) {
        try {
            System.err.println("brdzai-server: demo catalog: " + brdzai.importer.DemoReader.import(dsl, troves))
            return
        } catch (e: Exception) {
            if (System.nanoTime() > deadline) {
                System.err.println("brdzai-server: demo: can't import from $morsorUrl: $e")
                exitProcess(1)
            }
            System.err.println("brdzai-server: demo: waiting for $morsorUrl ($e)")
            Thread.sleep(5000)
        }
    }
}

fun main(args: Array<String>) {
    val ds = Config.dataSource()
    Database.migrate(ds)
    val dsl = Database.dsl(ds, Config.dialect())
    when {
        args.isEmpty() -> {
            val morsorUrl = System.getenv("BRDZAI_MORSOR_URL")?.takeIf { it.isNotBlank() } ?: run {
                System.err.println("brdzai-server: set BRDZAI_MORSOR_URL (users sign in with their morsor accounts)")
                exitProcess(2)
            }
            if (Config.demo) demoImport(dsl, morsorUrl)
            // The search index lives in memory, built from the catalog at each start: nothing to keep on disk.
            val started = System.nanoTime()
            val index = LuceneSearchIndex.inMemory().also { it.rebuild(CatalogDocs.all(dsl)) }
            System.err.println("brdzai-server: search index: ${index.count()} docs in ${(System.nanoTime() - started) / 1_000_000} ms")
            val tmdb = System.getenv("BRDZAI_TMDB_KEY")?.takeIf { it.isNotBlank() }?.let { Tmdb(it, SourceCache(dsl)) }
            if (tmdb == null) System.err.println("brdzai-server: BRDZAI_TMDB_KEY not set; no TMDB posters")
            val online = listOfNotNull(tmdb?.let(::TmdbSource), OpenLibrarySource(OpenLibrary(SourceCache(dsl))))
            val media = System.getenv("BRDZAI_MEDIA_ROOT")?.takeIf { it.isNotBlank() }?.let { MediaFiles(java.nio.file.Path.of(it)) }
            if (media == null) System.err.println("brdzai-server: BRDZAI_MEDIA_ROOT not set; no playing or downloading")
            val signer = MediaSigner(System.getenv("BRDZAI_MEDIA_SECRET")?.takeIf { it.isNotBlank() }?.toByteArray())
            val catalog = Catalog(dsl)
            val vidsTrove = System.getenv("BRDZAI_MORSOR_VIDS_WISHLIST_TROVE_ID")?.takeIf { it.isNotBlank() }
                ?: DEMO_VIDS_WISHLIST.takeIf { Config.demo } ?: run {
                System.err.println("brdzai-server: set BRDZAI_MORSOR_VIDS_WISHLIST_TROVE_ID (the morsor dynamic trove holding the vids wish list)")
                exitProcess(2)
            }
            val vidsWishlists = MorsorWishlists(morsorUrl, vidsTrove)
            // The vids wish list is never kept here; each request gets the caller's own (see Deps.remoteLists).
            val assistant = Assistant(index, catalog, online, editor = CatalogEditor(dsl),
                reindex = { id -> index.upsert(CatalogDocs.forIds(dsl, listOf(id))) },
                mediaUrl = media?.let { { id, download -> signer.url(id, download) } },
                remoteLists = mapOf(Assistant.VIDS_WISHLIST to RemoteWishlist.Unavailable),
                refusal = DEMO_REFUSAL.takeIf { Config.demo })
            val webRoot = System.getenv("BRDZAI_WEB_ROOT")?.takeIf { it.isNotBlank() }?.let { java.io.File(it) }
            if (webRoot == null) System.err.println("brdzai-server: BRDZAI_WEB_ROOT not set; no web page")
            val deps = Deps(assistant, MorsorAccounts(morsorUrl),
                CardImages(Posters(dsl, tmdb)::imageUrl), catalog, media, signer,
                remoteLists = { token -> mapOf(Assistant.VIDS_WISHLIST to vidsWishlists.forToken(token)) },
                webRoot = webRoot, demo = Config.demo)
            val port = Config.env("BRDZAI_PORT", "8080").toInt()
            embeddedServer(Netty, port = port) { module(deps) }.start(wait = true)
        }
        else -> { System.err.println(USAGE); exitProcess(2) }
    }
}
