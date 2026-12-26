import Foundation
import Observation
import BrdzaiKit
#if os(iOS)
import UIKit
#endif

/**
 * Where the server is and who is signed in. The address and the signed-in username are per-device
 * preferences; the token (from signing in) lives in the Keychain.
 */
@MainActor
@Observable
final class AppSettings {
    private static let serverKey = "serverURL"
    private static let usernameKey = "username"

    var serverURL: String { didSet { UserDefaults.standard.set(serverURL, forKey: Self.serverKey) } }
    private(set) var token: String { didSet { if token.isEmpty { TokenStore.delete() } else { TokenStore.save(token) } } }
    /** Who signed in on this device (shown in Settings). */
    private(set) var username: String { didSet { UserDefaults.standard.set(username, forKey: Self.usernameKey) } }
    /** Longest side, in pixels, of card pictures on this screen. */
    var imageSize: Int = 450

    init() {
        serverURL = UserDefaults.standard.string(forKey: Self.serverKey) ?? ""
        token = TokenStore.read() ?? ""
        username = UserDefaults.standard.string(forKey: Self.usernameKey) ?? ""
    }

    var isSetUp: Bool { url != nil && !token.isEmpty }
    var isSignedIn: Bool { !token.isEmpty }

    var url: URL? {
        let trimmed = serverURL.trimmingCharacters(in: .whitespaces)
        guard let u = URL(string: trimmed), u.scheme == "https" || u.scheme == "http", u.host() != nil else { return nil }
        return u
    }

    func client() -> BrdzaiClient? {
        guard let url, !token.isEmpty else { return nil }
        return BrdzaiClient(baseURL: url, token: token, imageSize: imageSize)
    }

    func signIn(username: String, password: String) async throws {
        guard let url else { throw ClientError("Enter the server address, starting with https:// or http://.") }
        let r = try await BrdzaiClient.signIn(baseURL: url, username: username, password: password, device: Self.deviceName)
        token = r.token
        self.username = r.username
    }

    /** Revokes the token on the server if it can, and forgets it here either way. */
    func signOut() async {
        if let client = client() { try? await client.signOut() }
        token = ""
        username = ""
    }

    private static var deviceName: String {
        #if os(iOS)
        "brdzai on \(UIDevice.current.model)"
        #else
        "brdzai on \(Host.current().localizedName ?? "Mac")"
        #endif
    }
}
