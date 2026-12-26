package brdzai.importer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

object Fixtures {
    private val dir: Path = Path.of(Fixtures::class.java.getResource("/morsor/troves")!!.toURI())

    /** Trove documents as morsor serves them, one file per trove id. */
    val troves = object : Troves {
        override fun ids() = dir.listDirectoryEntries("*.json").map { it.name.removeSuffix(".json") }
        override fun get(id: String): JsonObject? =
            dir.resolve("$id.json").takeIf { it.exists() }?.let { Json.parseToJsonElement(it.readText()).jsonObject }
    }
}
