package brdzai.wire

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Mirrors api/openapi.yaml. Clients only render these.

@Serializable
data class ChatRequest(
    val text: String,
    /** Longest side, in pixels, the client wants card thumbnails at; null: the server's default. */
    val imageSize: Int? = null,
)

@Serializable
sealed interface MessagePart

@Serializable
@SerialName("text")
data class TextPart(val text: String) : MessagePart

@Serializable
@SerialName("card")
data class CardPart(
    val workId: String,
    val kind: String,
    val title: String,
    val year: Int? = null,
    val subtitle: String? = null,
    /** Full-size image, absolute URL on its CDN; load it directly (no token). */
    val imageUrl: String? = null,
    /** The same image at the size the request asked for. */
    val thumbUrl: String? = null,
    val summary: String? = null,
    val facts: Map<String, String> = emptyMap(),
    val notes: List<String> = emptyList(),
    val actions: List<ActionRef> = emptyList(),
) : MessagePart

@Serializable
@SerialName("choices")
data class ChoicesPart(val prompt: String, val options: List<CardPart>) : MessagePart

@Serializable
@SerialName("media")
data class MediaPart(
    val fileId: String,
    val title: String,
    val streamUrl: String,
    val downloadUrl: String,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
) : MessagePart

@Serializable
data class ActionRef(
    val id: String,
    val label: String,
    val isDefault: Boolean = false,
    val url: String? = null, // for open-url actions; client opens it itself
    /** Text the user may edit before the action runs; the client posts the edited text as [ActionRequest.input]. */
    val input: String? = null,
)

@Serializable
data class ActionRequest(val input: String? = null, val imageSize: Int? = null)

@Serializable
data class ActionResult(val ok: Boolean, val parts: List<MessagePart> = emptyList())

@Serializable
data class Health(val status: String)

/** Server-sent event names on the /chat stream. Data is JSON. */
object ChatEvents {
    const val PART = "part" // data: MessagePart
    const val DONE = "done" // data: {}
    const val ERROR = "error" // data: {"message": "..."}
}

@Serializable
data class ErrorBody(val message: String)

@Serializable
data class SignInRequest(val username: String, val password: String, val device: String? = null)

@Serializable
data class SignInResponse(val token: String, val username: String)

@Serializable
data class Me(val username: String)

/** Shared JSON settings for the wire format. */
val WireJson = kotlinx.serialization.json.Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
    classDiscriminator = "type"
}
