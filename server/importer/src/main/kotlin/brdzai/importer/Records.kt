package brdzai.importer

import java.time.OffsetDateTime

/** One source row, normalized. The writer matches it to a work and attaches the rest. */
data class ImportRecord(
    val kind: String,
    val title: String,
    val year: Int? = null,
    val originalTitle: String? = null,
    /** source -> id, e.g. "imdb" -> "tt0064106". */
    val externalIds: Map<String, String> = emptyMap(),
    /** Title/kind/year from this source win over what's stored (e.g. IMDb over folder names). */
    val authoritative: Boolean = false,
    val holding: HoldingRec? = null,
    val list: ListRec? = null,
    val image: ImageRec? = null,
)

data class HoldingRec(val source: String, val label: String, val files: List<FileRec> = emptyList())

data class FileRec(
    val relPath: String,
    val sizeBytes: Long? = null,
    val durationS: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val codec: String? = null,
    val subtitles: List<String> = emptyList(),
)

data class ListRec(val slug: String, val origin: String, val addedAt: OffsetDateTime? = null)

data class ImageRec(val kind: String, val url: String, val source: String)

/** What a reader produced, plus rows it couldn't use. */
data class ReadResult(val records: List<ImportRecord>, val skipped: List<String> = emptyList())
