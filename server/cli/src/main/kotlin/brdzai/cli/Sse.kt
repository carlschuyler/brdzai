package brdzai.cli

/** Minimal server-sent-events reader: feed lines, get (event, data) pairs. */
class SseParser(private val onEvent: (String, String) -> Unit) {
    private var event = "message"
    private val data = StringBuilder()

    fun line(l: String) {
        when {
            l.isEmpty() -> {
                if (data.isNotEmpty()) onEvent(event, data.toString())
                event = "message"; data.clear()
            }
            l.startsWith(":") -> {}
            l.startsWith("event:") -> event = l.removePrefix("event:").trim()
            l.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(l.removePrefix("data:").removePrefix(" "))
            }
        }
    }

    fun end() = line("")
}
