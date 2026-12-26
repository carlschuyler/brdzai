import Foundation
import Observation

/** One turn in the transcript. */
public struct ChatEntry: Identifiable, Sendable {
    public enum Role: Sendable { case user, assistant, problem }
    public let id = UUID()
    public let role: Role
    public var parts: [MessagePart]
    public var text: String?

    public init(role: Role, parts: [MessagePart] = [], text: String? = nil) {
        self.role = role; self.parts = parts; self.text = text
    }
}

/** The exchange shown on screen, for this launch only. */
@MainActor
@Observable
public final class ChatStore {
    public private(set) var entries: [ChatEntry] = []
    public private(set) var busy = false
    private let client: () -> BrdzaiClient?

    /** [client] is asked each time, so changed settings apply at once; nil: not set up. */
    public init(client: @escaping () -> BrdzaiClient?) { self.client = client }

    public func newConversation() {
        entries = []
    }

    public func send(_ text: String) async {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !busy else { return }
        entries.append(ChatEntry(role: .user, text: text))
        guard let client = client() else { return problem("Set the server address and token in Settings.") }
        busy = true
        defer { busy = false }
        let index = entries.count
        entries.append(ChatEntry(role: .assistant))
        do {
            try await client.chat(text) { part in
                await MainActor.run { self.entries[index].parts.append(part) }
            }
            if entries[index].parts.isEmpty { entries.remove(at: index) }
        } catch {
            if entries[index].parts.isEmpty { entries.remove(at: index) }
            problem(error.localizedDescription)
        }
    }

    /** Runs a server action (not an open-url one); its result joins the transcript. */
    public func run(_ action: ActionRef, input: String? = nil) async {
        guard !busy else { return }
        guard let client = client() else { return problem("Set the server address and token in Settings.") }
        busy = true
        defer { busy = false }
        do {
            let r = try await client.act(action.id, input: input)
            entries.append(ChatEntry(role: .assistant, parts: r.parts))
        } catch {
            problem(error.localizedDescription)
        }
    }

    private func problem(_ message: String) {
        entries.append(ChatEntry(role: .problem, text: message))
    }
}
