import Foundation

// Mirrors api/openapi.yaml. The server leaves out nulls and defaults, so every
// optional or defaulted field decodes when missing.

public struct ChatRequest: Encodable, Sendable {
    public var text: String
    public var imageSize: Int?

    public init(text: String, imageSize: Int? = nil) {
        self.text = text
        self.imageSize = imageSize
    }
}

public struct ActionRequest: Encodable, Sendable {
    public var input: String?
    public var imageSize: Int?

    public init(input: String? = nil, imageSize: Int? = nil) {
        self.input = input
        self.imageSize = imageSize
    }
}

public struct ActionRef: Decodable, Sendable, Hashable, Identifiable {
    public var id: String
    public var label: String
    public var isDefault: Bool
    /** Open-url actions only: the client opens it itself. */
    public var url: String?
    /** Text the user may edit before the action runs; posted back as ActionRequest.input. */
    public var input: String?

    public init(id: String, label: String, isDefault: Bool = false, url: String? = nil, input: String? = nil) {
        self.id = id; self.label = label; self.isDefault = isDefault; self.url = url; self.input = input
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        label = try c.decode(String.self, forKey: .label)
        isDefault = try c.decodeIfPresent(Bool.self, forKey: .isDefault) ?? false
        url = try c.decodeIfPresent(String.self, forKey: .url)
        input = try c.decodeIfPresent(String.self, forKey: .input)
    }

    private enum CodingKeys: String, CodingKey { case id, label, isDefault, url, input }
}

public struct TextPart: Decodable, Sendable, Hashable {
    public var text: String
}

public struct CardPart: Decodable, Sendable, Hashable, Identifiable {
    public var workId: String
    public var kind: String
    public var title: String
    public var year: Int?
    public var subtitle: String?
    /** Full-size image, absolute URL on its CDN. Load it directly, never with the token. */
    public var imageUrl: String?
    /** The same image at the requested size. */
    public var thumbUrl: String?
    public var summary: String?
    public var facts: [String: String]
    public var notes: [String]
    public var actions: [ActionRef]

    public var id: String { workId }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        workId = try c.decode(String.self, forKey: .workId)
        kind = try c.decode(String.self, forKey: .kind)
        title = try c.decode(String.self, forKey: .title)
        year = try c.decodeIfPresent(Int.self, forKey: .year)
        subtitle = try c.decodeIfPresent(String.self, forKey: .subtitle)
        imageUrl = try c.decodeIfPresent(String.self, forKey: .imageUrl)
        thumbUrl = try c.decodeIfPresent(String.self, forKey: .thumbUrl)
        summary = try c.decodeIfPresent(String.self, forKey: .summary)
        facts = try c.decodeIfPresent([String: String].self, forKey: .facts) ?? [:]
        notes = try c.decodeIfPresent([String].self, forKey: .notes) ?? []
        actions = try c.decodeIfPresent([ActionRef].self, forKey: .actions) ?? []
    }

    private enum CodingKeys: String, CodingKey {
        case workId, kind, title, year, subtitle, imageUrl, thumbUrl, summary, facts, notes, actions
    }
}

public struct ChoicesPart: Decodable, Sendable, Hashable {
    public var prompt: String
    public var options: [CardPart]
}

public struct MediaPart: Decodable, Sendable, Hashable {
    public var fileId: String
    public var title: String
    /** Server-relative, signed: open it without the token. */
    public var streamUrl: String
    public var downloadUrl: String
    public var mimeType: String?
    public var sizeBytes: Int64?
}

public enum MessagePart: Decodable, Sendable, Hashable {
    case text(TextPart)
    case card(CardPart)
    case choices(ChoicesPart)
    case media(MediaPart)
    /** A part type this client doesn't know yet; shown as nothing. */
    case unknown(String)

    public init(from decoder: Decoder) throws {
        let type = try decoder.container(keyedBy: TypeKey.self).decode(String.self, forKey: .type)
        let single = try decoder.singleValueContainer()
        switch type {
        case "text": self = .text(try single.decode(TextPart.self))
        case "card": self = .card(try single.decode(CardPart.self))
        case "choices": self = .choices(try single.decode(ChoicesPart.self))
        case "media": self = .media(try single.decode(MediaPart.self))
        default: self = .unknown(type)
        }
    }

    private enum TypeKey: String, CodingKey { case type }
}

public struct ActionResult: Decodable, Sendable {
    public var ok: Bool
    public var parts: [MessagePart]

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        ok = try c.decode(Bool.self, forKey: .ok)
        parts = try c.decodeIfPresent([MessagePart].self, forKey: .parts) ?? []
    }

    private enum CodingKeys: String, CodingKey { case ok, parts }
}

public struct ErrorBody: Decodable, Sendable { public var message: String }
public struct Health: Decodable, Sendable { public var status: String }

public struct SignInRequest: Encodable, Sendable {
    public var username: String
    public var password: String
    /** Names this device's token. */
    public var device: String?

    public init(username: String, password: String, device: String? = nil) {
        self.username = username
        self.password = password
        self.device = device
    }
}

public struct SignInResponse: Decodable, Sendable, Equatable {
    public var token: String
    public var username: String
}

public struct Me: Decodable, Sendable { public var username: String }

/** Server-sent event names on /chat. */
public enum ChatEvent {
    public static let part = "part"
    public static let done = "done"
    public static let error = "error"
}
