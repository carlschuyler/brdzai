package brdzai.assist

import brdzai.core.Catalog
import brdzai.core.CatalogEditor
import brdzai.core.FileInfo
import brdzai.core.Kinds
import brdzai.core.Titles
import brdzai.core.WorkDetails
import brdzai.search.SearchHit
import brdzai.search.SearchIndex
import brdzai.search.SearchQuery
import brdzai.sources.Candidate
import brdzai.sources.RemoteWishlist
import brdzai.sources.OnlineSource
import brdzai.wire.ActionRef
import brdzai.wire.ActionResult
import brdzai.wire.CardPart
import brdzai.wire.ChoicesPart
import brdzai.wire.MediaPart
import brdzai.wire.MessagePart
import brdzai.wire.TextPart
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Turns a user message into reply parts: interpret, search the catalog and
 * online sources in parallel, merge (online results that are already in the
 * catalog are dropped), and render cards/choices.
 */
class Assistant(
    private val index: SearchIndex,
    private val catalog: Catalog,
    private val online: List<OnlineSource> = emptyList(),
    private val interpreter: Interpreter = RuleInterpreter,
    private val onlineTimeoutMs: Long = 4000,
    /** Null: read-only (no add-to-list actions). */
    private val editor: CatalogEditor? = null,
    /** Refreshes one work in the search index after an edit. */
    private val reindex: (Long) -> Unit = {},
    /** Playable/downloadable URL for a media file; null: no play/download actions. */
    private val mediaUrl: ((fileId: Long, download: Boolean) -> String)? = null,
    /** Wish lists kept elsewhere (by slug): adds go there and nothing is stored here. */
    private val remoteLists: Map<String, RemoteWishlist> = emptyMap(),
    private val shared: Shared = Shared(),
    /** Set: adds are offered as usual, but answered with this (a demo, where nothing changes). */
    private val refusal: String? = null,
) {
    /** State kept across requests, shared by the copies [forUser] makes. */
    class Shared internal constructor() {
        /** Online results seen recently, so "show" needn't ask the source again. Transitory. */
        internal val seen = object : LinkedHashMap<String, Candidate>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Candidate>?) = size > 2000
        }
        @Volatile internal var listNames: Map<String, String>? = null
    }

    /** This assistant with one user's remote lists (theirs, reached as them); everything else shared. */
    fun forUser(remoteLists: Map<String, RemoteWishlist>): Assistant =
        Assistant(index, catalog, online, interpreter, onlineTimeoutMs, editor, reindex, mediaUrl, this.remoteLists + remoteLists, shared,
            refusal)

    companion object {
        const val MAX_CHOICES = 6
        const val MAX_ONLINE = 5
        /** Top hit is "the one" when it outscores the runner-up by this factor. */
        const val CLEAR_WINNER = 1.35f
        private const val SHOW = "show:"
        private const val ADD = "add:"
        /** "new:LIST:KIND", input "Title (Year)": create the work as typed and put it on the list. */
        private const val NEW = "new:"
        private const val PLAY = "play:"
        private const val DOWNLOAD = "download:"
        const val VIDS_WISHLIST = "vids-wishlist"
        const val BOOK_WISHLIST = "book-wishlist"
        private val DEFAULT_LIST_NAMES = mapOf(VIDS_WISHLIST to "Vids wish list", BOOK_WISHLIST to "Book wish list")

        /** The wish list a kind of thing goes on. */
        fun wishlistFor(kind: String): String? = when (kind) {
            in Kinds.family(Kinds.MOVIE) -> VIDS_WISHLIST
            in Kinds.family(Kinds.BOOK) -> BOOK_WISHLIST
            else -> null
        }
        /** A year ending the text: "Black Box 2020", "Black Box (2020)". */
        private val YEAR = Regex("""\s*\(?\b((?:18|19|20)\d{2})\)?\s*$""")
        /** Results asked of a source when a year was typed, so that year's one is likely among them. */
        private const val YEAR_POOL = 20

        /** "Black Box (2020)" -> ("Black Box", 2020); no year (or nothing but one) -> (text, null). */
        fun splitTyped(text: String): Pair<String, Int?> {
            val m = YEAR.find(text) ?: return text.trim() to null
            val title = text.substring(0, m.range.first).trim()
            return if (title.isEmpty()) text.trim() to null else title to m.groupValues[1].toInt()
        }
        private val log = LoggerFactory.getLogger(Assistant::class.java)
    }

    private val seen get() = shared.seen

    fun reply(text: String): List<MessagePart> = when (val intent = interpreter.interpret(text)) {
        null -> listOf(TextPart("Type a title, a name, or an IMDb/ISBN/Amazon id."))
        is Intent.Lookup -> lookup(intent)
        is Intent.Search -> search(intent)
        is Intent.Collection -> collection(intent)
    }

    private val listNames: Map<String, String>
        get() = shared.listNames ?: catalog.listNames().also { shared.listNames = it }

    /**
     * Runs an action from a card or choice: "show:REF", "add:LIST:REF" (REF = catalog id or online id),
     * or "new:LIST:KIND" with [input].
     */
    fun act(actionId: String, input: String? = null): ActionResult {
        if (refusal != null && (actionId.startsWith(ADD) || actionId.startsWith(NEW))) {
            return ActionResult(false, listOf(TextPart(refusal)))
        }
        if (actionId.startsWith(ADD)) return add(actionId.removePrefix(ADD))
        if (actionId.startsWith(NEW)) return addTyped(actionId.removePrefix(NEW), input)
        if (actionId.startsWith(PLAY)) return media(actionId.removePrefix(PLAY))
        if (actionId.startsWith(DOWNLOAD)) return media(actionId.removePrefix(DOWNLOAD))
        if (!actionId.startsWith(SHOW)) return unavailable()
        val ref = actionId.removePrefix(SHOW)
        ref.toLongOrNull()?.let { id ->
            val d = catalog.details(id) ?: return ActionResult(false, listOf(TextPart("That item is gone.")))
            return ActionResult(true, listOf(card(d)))
        }
        val source = online.firstOrNull { ref.startsWith(it.prefix + ":") } ?: return unavailable()
        val c = runCatching { source.details(ref) }.onFailure { log.warn("details {} failed", ref, it) }.getOrNull()
            ?: synchronized(seen) { seen[ref] }
            ?: return ActionResult(false, listOf(TextPart("Couldn't get that from ${source.prefix} right now.")))
        // The fuller record may reveal it's already in the catalog.
        inCatalog(c)?.let { id -> return ActionResult(true, listOf(card(catalog.details(id)!!))) }
        return ActionResult(true, listOf(onlineCard(c)))
    }

    private fun add(rest: String): ActionResult {
        val slug = rest.substringBefore(':')
        val ref = rest.substringAfter(':', "")
        remoteLists[slug]?.let { return addRemote(it, slug, ref) }
        val editor = editor ?: return unavailable()
        val listName = listNames[slug] ?: return unavailable()
        val workId = ref.toLongOrNull()?.takeIf { catalog.details(it) != null } ?: run {
            val source = online.firstOrNull { ref.startsWith(it.prefix + ":") } ?: return unavailable()
            val c = runCatching { source.details(ref) }.getOrNull() ?: synchronized(seen) { seen[ref] }
                ?: return ActionResult(false, listOf(TextPart("Couldn't get that from ${source.prefix} right now; try again.")))
            inCatalog(c) ?: editor.create(newWork(c, source.prefix))
        }
        return addToList(editor, workId, slug, listName)
    }

    /** Puts a catalog work or online result on a remote wish list, as "Title (Year)". */
    private fun addRemote(remote: RemoteWishlist, slug: String, ref: String): ActionResult {
        if (!remote.available) return unavailable()
        val d = ref.toLongOrNull()?.let { catalog.details(it) }
        val c = if (d != null) null else {
            val source = online.firstOrNull { ref.startsWith(it.prefix + ":") } ?: return unavailable()
            runCatching { source.details(ref) }.getOrNull() ?: synchronized(seen) { seen[ref] }
                ?: return ActionResult(false, listOf(TextPart("Couldn't get that from ${source.prefix} right now; try again.")))
        }
        val work = d ?: inCatalog(c!!)?.let { catalog.details(it) }
        val (title, year) = work?.let { it.title to it.year } ?: (c!!.title to c.year)
        return remoteResult(remote, slug, title, year) { work?.let(::card) ?: onlineCard(c!!) }
    }

    private fun remoteResult(remote: RemoteWishlist, slug: String, title: String, year: Int?, card: () -> CardPart): ActionResult {
        val name = listName(slug)
        val msg = when (remote.add(title, year)) {
            RemoteWishlist.Added.ADDED -> "Added to your $name."
            RemoteWishlist.Added.ALREADY -> "Already on your $name."
            RemoteWishlist.Added.FAILED -> return ActionResult(false, listOf(TextPart("Couldn't add it to your $name right now; try again.")))
        }
        return ActionResult(true, listOf(TextPart(msg), card()))
    }

    private fun listName(slug: String) = listNames[slug] ?: DEFAULT_LIST_NAMES[slug] ?: slug

    /** Creates a work from typed "Title (Year)" (or reuses one with exactly that title and year) and lists it. */
    private fun addTyped(rest: String, input: String?): ActionResult {
        val slug = rest.substringBefore(':')
        val kind = rest.substringAfter(':', "")
        remoteLists[slug]?.let { remote ->
            if (!remote.available || wishlistFor(kind) != slug) return unavailable()
            val (title, year) = Titles.splitYear(input?.trim().orEmpty())
            if (title.isEmpty()) return ActionResult(false, listOf(TextPart("Type a title to add.")))
            return remoteResult(remote, slug, title, year) {
                CardPart(workId = "typed", kind = kind, title = title, year = year, notes = listOf("On your ${listName(slug)}"))
            }
        }
        val editor = editor ?: return unavailable()
        val listName = listNames[slug]?.takeIf { wishlistFor(kind) == slug } ?: return unavailable()
        val (title, year) = Titles.splitYear(input?.trim().orEmpty())
        if (title.isEmpty()) return ActionResult(false, listOf(TextPart("Type a title to add.")))
        val workId = year?.let { catalog.matchTitle(title, it, kind) }
            ?.takeIf { id -> catalog.details(id)?.title?.let(Titles::normalize) == Titles.normalize(title) }
            ?: editor.create(CatalogEditor.NewWork(kind = kind, title = title, year = year))
        return addToList(editor, workId, slug, listName)
    }

    private fun addToList(editor: CatalogEditor, workId: Long, slug: String, listName: String): ActionResult {
        val added = editor.addToList(workId, slug)
        reindex(workId)
        val msg = if (added) "Added to your $listName." else "Already on your $listName."
        return ActionResult(true, listOf(TextPart(msg), card(catalog.details(workId)!!)))
    }

    private fun media(ref: String): ActionResult {
        val urls = mediaUrl ?: return unavailable()
        val id = ref.toLongOrNull() ?: return unavailable()
        val (f, title) = catalog.file(id) ?: return ActionResult(false, listOf(TextPart("That file is gone.")))
        return ActionResult(true, listOf(MediaPart(
            fileId = id.toString(),
            title = title,
            streamUrl = urls(id, false),
            downloadUrl = urls(id, true),
            sizeBytes = f.sizeBytes,
        )))
    }

    /** Play and Download for the main (largest) file of something you hold. */
    private fun mediaActions(d: WorkDetails): List<ActionRef> {
        if (mediaUrl == null) return emptyList()
        val main = d.holdings.flatMap { it.files }.maxByOrNull { it.sizeBytes ?: 0 } ?: return emptyList()
        return listOf(ActionRef("$PLAY${main.id}", "Play", isDefault = true), ActionRef("$DOWNLOAD${main.id}", "Download"))
    }

    private fun newWork(c: Candidate, prefix: String) = CatalogEditor.NewWork(
        kind = c.kind,
        title = c.title,
        year = c.year,
        originalTitle = c.originalTitle,
        externalIds = buildList {
            c.imdbId?.let { add("imdb" to it) }
            // Same id formats the poster lookup stores: tmdb "movie/348", openlibrary "OL893415W".
            when (prefix) {
                "tmdb" -> add("tmdb" to c.id.removePrefix("tmdb:").replace(':', '/'))
                "ol" -> add("openlibrary" to c.id.removePrefix("ol:"))
            }
            c.isbn13s.take(20).forEach { add("isbn13" to it) }
        },
        imageUrl = c.imageUrl,
        imageSource = prefix,
    )

    /** "Add to …" for things not held and not already on their wish list. */
    private fun addAction(kind: String, ref: String, held: Boolean, onLists: List<String>, title: String, year: Int?): ActionRef? {
        if (held) return null
        val slug = wishlistFor(kind) ?: return null
        val remote = remoteLists[slug]
        val offer = if (remote != null) remote.available && !remote.contains(title, year) else editor != null && slug !in onLists
        return if (offer) ActionRef("$ADD$slug:$ref", "Add to ${listName(slug)}", isDefault = true) else null
    }

    /** "On your …" for the remote wish list this kind goes on, if it's there. */
    private fun remoteNote(kind: String, title: String, year: Int?): String? {
        val slug = wishlistFor(kind) ?: return null
        return remoteLists[slug]?.takeIf { it.contains(title, year) }?.let { "On your ${listName(slug)}" }
    }

    private fun unavailable() = ActionResult(false, listOf(TextPart("That action isn't available.")))

    private fun lookup(l: Intent.Lookup): List<MessagePart> {
        catalog.findByExternalId(l.source, l.value)?.let { return listOf(card(catalog.details(it)!!)) }
        val found = online.firstNotNullOfOrNull { s -> runCatching { s.lookup(l.source, l.value) }.getOrNull() }
            ?: return listOf(TextPart("${label(l.source)} ${l.value} isn't in your catalog, and wasn't found online."))
        remember(listOf(found))
        return listOf(TextPart("Not in your catalog."), onlineCard(found))
    }

    private fun search(s: Intent.Search): List<MessagePart> {
        val onlineFuture = onlineSearch(s)
        var hits = index.search(SearchQuery(s.text, kinds = s.kinds, limit = MAX_CHOICES + 1)).hits
        // A leading hint word may really be part of the title ("Movie 43").
        if (hits.isEmpty() && s.kinds.isNotEmpty()) hits = index.search(SearchQuery(s.original, limit = MAX_CHOICES + 1)).hits
        val details = catalog.details(hits.map { it.id.toLong() })
        val ranked = hits.filter { it.id.toLong() in details }.map { details.getValue(it.id.toLong()) to it }

        val onlineHits = runCatching { onlineFuture.get(onlineTimeoutMs, TimeUnit.MILLISECONDS) }
            .onFailure { log.warn("online search timed out or failed for '{}'", s.text) }.getOrDefault(emptyList())
        val extras = onlineHits.filter { c -> ranked.none { (d, _) -> same(d, c) } && inCatalog(c) == null }
        remember(extras)

        // An exact catalog hit (title, and year if one was typed) needs no online alternatives.
        val (typedTitle, year) = splitTyped(s.text)
        // Spacing aside: "Ikarie XB1" is "Ikarie XB 1".
        fun key(t: String) = Titles.normalize(t).replace(" ", "")
        fun exact(title: String, original: String?, y: Int?) = listOfNotNull(title, original).any { t ->
            key(t) == key(typedTitle) && (year == null || y == year) ||
                year != null && key(t) == key(s.text) // "Blade Runner 2049"
        }
        val exact = ranked.firstOrNull()?.first?.let { exact(it.title, null, it.year) } == true
        val exactAnywhere = ranked.any { (d, _) -> exact(d.title, d.originalTitle, d.year) } ||
            onlineHits.any { exact(it.title, it.originalTitle, it.year) }
        return buildList {
            if (ranked.isEmpty()) {
                add(TextPart(if (extras.isEmpty()) "Nothing matches “${s.original}”." else "Not in your catalog."))
            } else {
                addAll(catalogParts(ranked))
            }
            if (extras.isNotEmpty() && (ranked.isEmpty() || !exact)) {
                if (ranked.isEmpty() && extras.size == 1) add(onlineCard(extras.single()))
                else add(ChoicesPart(if (ranked.isEmpty()) "Found online:" else "Not in your catalog:", extras.take(MAX_ONLINE).map(::onlineChoice)))
            }
            if (!exactAnywhere) typedCard(typedTitle, year, s.kinds)?.let(::add)
        }
    }

    /** "Add it as typed": the typed title, title-cased, with the year in parens; editable before it's added. */
    private fun typedCard(typed: String, year: Int?, hinted: Set<String>): CardPart? {
        val title = Titles.titleCase(typed)
        if (Titles.normalize(title).isEmpty()) return null
        val text = title + (year?.let { " ($it)" } ?: "")
        // A hint picks the list and kind; otherwise offer each wish list.
        val kinds = hinted.ifEmpty { setOf(Kinds.MOVIE, Kinds.BOOK) }
        val actions = listOf(Kinds.MOVIE, Kinds.BOOK).mapNotNull { family ->
            val kind = kinds.firstOrNull { it in Kinds.family(family) } ?: return@mapNotNull null
            val slug = wishlistFor(kind)?.takeIf { remoteLists[it]?.available ?: (editor != null && it in listNames) } ?: return@mapNotNull null
            ActionRef("$NEW$slug:$kind", "Add to ${listName(slug)} as typed", input = text)
        }
        if (actions.isEmpty()) return null
        return CardPart(
            workId = "typed",
            kind = hinted.firstOrNull() ?: "title",
            title = title,
            year = year,
            notes = listOf("No exact match; add it as you typed it"),
            actions = actions,
        )
    }

    /** Every item of a franchise, in order, each marked as yours / on a list / not in the catalog. */
    private fun collection(c: Intent.Collection): List<MessagePart> {
        val found = online.firstNotNullOfOrNull { src ->
            runCatching { src.collection(c.name) }.onFailure { log.warn("{} collection failed", src.prefix, it) }.getOrNull()
        } ?: return search(c.fallback)
        val inCat = found.items.map { cand -> cand to inCatalog(cand) }
        val details = catalog.details(inCat.mapNotNull { it.second })
        remember(inCat.filter { it.second == null }.map { it.first })
        val options = inCat.map { (cand, id) -> id?.let { details[it] }?.let(::choice) ?: onlineChoice(cand).copy(notes = listOf("Not in your catalog")) }
        val have = inCat.count { (_, id) -> id != null && details[id]?.holdings?.isNotEmpty() == true }
        val listed = inCat.count { (_, id) -> id != null && details[id]?.holdings?.isEmpty() == true && details[id]?.lists?.isNotEmpty() == true }
        val summary = buildList {
            add("${found.items.size} ${if (found.items.size == 1) "title" else "titles"}")
            add("you have $have")
            if (listed > 0) add("$listed more on your lists")
        }.joinToString(", ")
        return listOf(TextPart("${found.name}: $summary."), ChoicesPart(found.name + ":", options))
    }

    private fun catalogParts(ranked: List<Pair<WorkDetails, SearchHit>>): List<MessagePart> {
        val (top, topHit) = ranked.first()
        val runnerUp = ranked.getOrNull(1)?.second
        return if (runnerUp == null || topHit.score >= runnerUp.score * CLEAR_WINNER) {
            buildList {
                add(card(top))
                val others = ranked.drop(1).take(MAX_CHOICES - 1)
                if (others.isNotEmpty()) add(ChoicesPart("Also matching:", others.map { choice(it.first) }))
            }
        } else {
            listOf(ChoicesPart("Which one?", ranked.take(MAX_CHOICES).map { choice(it.first) }))
        }
    }

    /** Sources whose kinds fit the hint, queried in parallel; half the results each when unhinted. */
    private fun onlineSearch(s: Intent.Search): CompletableFuture<List<Candidate>> {
        val sources = online.filter { s.kinds.isEmpty() || it.kinds.any { k -> k in s.kinds } }
        if (sources.isEmpty()) return CompletableFuture.completedFuture(emptyList())
        val per = if (sources.size == 1) MAX_ONLINE else (MAX_ONLINE + 1) / 2
        // Sources match words, not years: ask for the title alone, then put that year's results first.
        val (title, year) = splitTyped(s.text)
        fun ask(src: OnlineSource) =
            if (year == null) src.search(s.text, per)
            else src.search(title, YEAR_POOL).sortedBy { it.year != year }.take(per)
        val futures = sources.map { src ->
            CompletableFuture.supplyAsync { runCatching { ask(src) }
                .onFailure { log.warn("{} search failed", src.prefix, it) }.getOrDefault(emptyList()) }
        }
        return CompletableFuture.allOf(*futures.toTypedArray()).thenApply { _ -> interleave(futures.map { it.join() }) }
    }

    private fun interleave(lists: List<List<Candidate>>): List<Candidate> =
        (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }

    /** Same work: same kind family, same normalized title (or original title), same year when both known. */
    private fun same(d: WorkDetails, c: Candidate): Boolean {
        if (c.imdbId != null && d.externalIds["imdb"] == c.imdbId) return true
        if (c.isbn13s.isNotEmpty() && d.externalIds["isbn13"] in c.isbn13s) return true
        if (c.kind !in Kinds.family(d.kind)) return false
        val titles = listOfNotNull(c.title, c.originalTitle).map(Titles::normalize)
        val match = Titles.normalize(d.title) in titles || d.originalTitle?.let { Titles.normalize(it) in titles } == true
        return match && (d.year == null || c.year == null || d.year == c.year)
    }

    private fun inCatalog(c: Candidate): Long? =
        c.imdbId?.let { catalog.findByExternalId("imdb", it) }
            ?: catalog.findByAnyExternalId("isbn13", c.isbn13s.take(50))
            ?: c.year?.let { catalog.matchTitle(c.title, it, c.kind) }

    private fun remember(cs: List<Candidate>) = synchronized(seen) { cs.forEach { seen[it.id] = it } }

    private fun choice(d: WorkDetails): CardPart = card(d).copy(
        facts = emptyMap(),
        actions = listOf(ActionRef(SHOW + d.id, "Show", isDefault = true)),
    )

    fun card(d: WorkDetails): CardPart = CardPart(
        workId = d.id.toString(),
        kind = d.kind,
        title = d.title,
        year = d.year,
        subtitle = d.originalTitle?.takeIf { it != d.title },
        // The stored image, if any; the server looks up a poster/cover for the rest before replying.
        imageUrl = d.imageUrl,
        facts = facts(d),
        notes = notes(d),
        actions = mediaActions(d) + listOfNotNull(
            addAction(d.kind, d.id.toString(), d.holdings.isNotEmpty(), d.lists.map { it.slug }, d.title, d.year),
            d.externalIds["imdb"]?.let { ActionRef("open-imdb", "IMDb", url = "https://www.imdb.com/title/$it/") },
        ),
    )

    private fun onlineCard(c: Candidate): CardPart = CardPart(
        workId = c.id,
        kind = c.kind,
        title = c.title,
        year = c.year,
        subtitle = c.people.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: c.originalTitle,
        imageUrl = c.imageUrl,
        summary = c.summary?.let { if (it.length > 600) it.take(600).substringBeforeLast(' ') + "…" else it },
        notes = listOfNotNull("Not in your catalog · from ${c.sourceName}", remoteNote(c.kind, c.title, c.year)),
        actions = listOfNotNull(
            addAction(c.kind, c.id, held = false, onLists = emptyList(), title = c.title, year = c.year),
            c.webUrl?.let { ActionRef("open-web", c.sourceName, url = it) },
            c.imdbId?.let { ActionRef("open-imdb", "IMDb", url = "https://www.imdb.com/title/$it/") },
        ),
    )

    private fun onlineChoice(c: Candidate): CardPart = onlineCard(c).copy(
        summary = null,
        notes = listOf(c.sourceName),
        actions = listOf(ActionRef(SHOW + c.id, "Show", isDefault = true)),
    )

    private fun facts(d: WorkDetails): Map<String, String> = buildMap {
        val files = d.holdings.flatMap { it.files }
        if (files.isNotEmpty()) put("Files", filesSummary(files))
        d.externalIds["isbn13"]?.let { put("ISBN", it) }
    }

    private fun notes(d: WorkDetails): List<String> = buildList {
        if (d.holdings.isNotEmpty()) {
            add("You have it: " + d.holdings.joinToString(", ") { h -> holdingLabel(h.source, h.label) })
        }
        // Lists kept elsewhere are reported from there, not from what was imported here.
        d.lists.filter { it.slug !in remoteLists }.forEach { add("On your ${it.name}") }
        remoteNote(d.kind, d.title, d.year)?.let(::add)
    }

    private fun holdingLabel(source: String, label: String?): String {
        val where = when (source) { "nas" -> "NAS"; else -> source.replaceFirstChar { it.uppercase() } }
        return if (label.isNullOrBlank()) where else "$where (${label.replace('-', ' ')})"
    }

    private fun filesSummary(files: List<FileInfo>): String {
        val main = files.maxBy { it.sizeBytes ?: 0 }
        val parts = buildList {
            if (files.size > 1) add("${files.size} files")
            main.durationS?.let { add(duration(it)) }
            main.height?.let { add(resolution(it)) }
            main.codec?.let { add(it) }
            main.sizeBytes?.let { add(size(it)) }
            if (main.subtitles.isNotEmpty()) add("subs: " + main.subtitles.joinToString(" "))
        }
        return parts.joinToString(" · ")
    }

    private fun duration(s: Int) = if (s >= 3600) "%dh %02dm".format(s / 3600, s % 3600 / 60) else "${s / 60}m"
    private fun resolution(h: Int) = when { h >= 2000 -> "4K"; h >= 1000 -> "1080p"; h >= 700 -> "720p"; else -> "SD" }
    private fun size(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / (1L shl 30).toDouble()) else "${b shr 20} MB"

    private fun label(source: String) = when (source) { "imdb" -> "IMDb"; "isbn13" -> "ISBN"; "asin" -> "Amazon item"; else -> source }
}
