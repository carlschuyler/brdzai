import Foundation

public struct ClientError: LocalizedError, Sendable {
    public let message: String
    public init(_ message: String) { self.message = message }
    public var errorDescription: String? { message }

    /** What answered isn't brdzai (a web page, say): the address is wrong. */
    static let notBrdzai = ClientError("That address isn't a brdzai server.")
}

/** Decodes brdzai's JSON reply; anything else means the address isn't brdzai. */
private func decodeReply<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
    do { return try JSONDecoder().decode(type, from: data) } catch { throw ClientError.notBrdzai }
}

/** Talks to the brdzai server with a bearer token. Images and media links are opened elsewhere, without the token. */
public struct BrdzaiClient: Sendable {
    public let baseURL: URL
    private let token: String
    /** Longest side, in pixels, wanted for card thumbnails. */
    private let imageSize: Int?
    private let session: URLSession

    public init(baseURL: URL, token: String, imageSize: Int? = nil, session: URLSession = .shared) {
        self.baseURL = baseURL
        self.token = token
        self.imageSize = imageSize
        self.session = session
    }

    /** Sends [text]; calls [onPart] as parts arrive. */
    public func chat(_ text: String, onPart: @Sendable (MessagePart) async -> Void) async throws {
        var req = request("chat")
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        req.httpBody = try JSONEncoder().encode(ChatRequest(text: text, imageSize: imageSize))
        let (bytes, response) = try await call { try await session.bytes(for: req) }
        try check(response)

        var error: String?
        var events: [(String, String)] = []
        var parser = SSEParser { events.append(($0, $1)) }
        let decoder = JSONDecoder()
        func handle() async throws {
            for (event, data) in events {
                let json = Data(data.utf8)
                switch event {
                case ChatEvent.part: await onPart(try decoder.decode(MessagePart.self, from: json))
                case ChatEvent.error: error = (try? decoder.decode(ErrorBody.self, from: json))?.message ?? "Something went wrong."
                default: break
                }
            }
            events.removeAll()
        }
        for try await line in bytes.lines {
            parser.line(line)
            try await handle()
        }
        parser.finish()
        try await handle()
        if let error { throw ClientError(error) }
    }

    public func act(_ actionId: String, input: String? = nil) async throws -> ActionResult {
        let id = actionId.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed.subtracting(CharacterSet(charactersIn: "/"))) ?? actionId
        var req = request("actions/" + id)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONEncoder().encode(ActionRequest(input: input, imageSize: imageSize))
        let (data, response) = try await call { try await session.data(for: req) }
        try check(response)
        return try JSONDecoder().decode(ActionResult.self, from: data)
    }

    /** Who the token belongs to; throws if the server doesn't answer or the sign-in is no good. */
    public func me() async throws -> String {
        var req = request("auth/me")
        req.httpMethod = "GET"
        let (data, response) = try await call { try await session.data(for: req) }
        try check(response)
        return try decodeReply(Me.self, from: data).username
    }

    /** Revokes this client's token on the server. */
    public func signOut() async throws {
        var req = request("auth/sign-out")
        req.httpMethod = "POST"
        let (_, response) = try await call { try await session.data(for: req) }
        try check(response)
    }

    /** Signs in with username and password; returns this device's token. */
    public static func signIn(baseURL: URL, username: String, password: String, device: String?,
                              session: URLSession = .shared) async throws -> SignInResponse {
        var req = URLRequest(url: baseURL.appending(path: "auth/sign-in"))
        req.httpMethod = "POST"
        req.timeoutInterval = 60
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONEncoder().encode(SignInRequest(username: username, password: password, device: device))
        let data: Data, response: URLResponse
        do { (data, response) = try await session.data(for: req) } catch let e as URLError {
            throw ClientError("Can't reach the server (\(e.localizedDescription)).")
        }
        guard let http = response as? HTTPURLResponse else { throw ClientError("No answer from the server.") }
        switch http.statusCode {
        case 200: return try decodeReply(SignInResponse.self, from: data)
        case 404, 405: throw ClientError.notBrdzai
        case 400, 401, 503:
            throw ClientError((try? JSONDecoder().decode(ErrorBody.self, from: data))?.message ?? "Couldn't sign in (\(http.statusCode)).")
        default: throw ClientError("The server answered with an error (\(http.statusCode)).")
        }
    }

    /** A server-relative link (media) made absolute. */
    public func absolute(_ path: String) -> URL? {
        URL(string: path, relativeTo: baseURL)?.absoluteURL
    }

    private func request(_ path: String) -> URLRequest {
        var req = URLRequest(url: baseURL.appending(path: path))
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.timeoutInterval = 60
        return req
    }

    private func call<T>(_ f: () async throws -> T) async throws -> T {
        do { return try await f() } catch let e as URLError {
            throw ClientError("Can't reach the server (\(e.localizedDescription)).")
        }
    }

    private func check(_ response: URLResponse) throws {
        guard let http = response as? HTTPURLResponse else { throw ClientError("No answer from the server.") }
        switch http.statusCode {
        case 200..<300: return
        case 401: throw ClientError("You're signed out. Sign in again in Settings.")
        case 503: throw ClientError("The server can't check your sign-in right now. Try again shortly.")
        default: throw ClientError("The server answered with an error (\(http.statusCode)).")
        }
    }
}
