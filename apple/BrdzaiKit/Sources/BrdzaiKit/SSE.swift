import Foundation

/**
 * Server-sent events, fed one line at a time. An event ends at a blank line,
 * or when the next `event:` line starts (URLSession's line sequence drops
 * blank lines), or at [finish].
 */
public struct SSEParser {
    private var event: String?
    private var data: [String] = []
    private let emit: (String, String) -> Void

    public init(emit: @escaping (_ event: String, _ data: String) -> Void) { self.emit = emit }

    public mutating func line(_ raw: String) {
        let line = raw.hasSuffix("\r") ? String(raw.dropLast()) : raw
        if line.isEmpty { flush(); return }
        if line.hasPrefix(":") { return } // comment
        let (field, value) = split(line)
        switch field {
        case "event": flush(); event = value
        case "data": data.append(value)
        default: break
        }
    }

    public mutating func finish() { flush() }

    private mutating func flush() {
        if event != nil || !data.isEmpty { emit(event ?? "message", data.joined(separator: "\n")) }
        event = nil
        data = []
    }

    private func split(_ line: String) -> (String, String) {
        guard let colon = line.firstIndex(of: ":") else { return (line, "") }
        var value = line[line.index(after: colon)...]
        if value.first == " " { value = value.dropFirst() }
        return (String(line[..<colon]), String(value))
    }
}
