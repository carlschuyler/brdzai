import Foundation
import Security

/** The API token, kept in the Keychain (this device only). */
public enum TokenStore {
    private static let service = "brdzai"
    private static let account = "token"

    /**
     * The modern Keychain needs a signed app with a team. A Mac build signed for
     * this Mac only lacks that entitlement, so it falls back to the login keychain.
     */
    private static func query(modern: Bool) -> [String: Any] {
        var q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: service,
                                kSecAttrAccount as String: account]
        if modern { q[kSecUseDataProtectionKeychain as String] = true }
        return q
    }

    /** Runs [op] against the modern Keychain, else (missing entitlement) the login keychain. */
    private static func attempt(_ op: ([String: Any]) -> OSStatus) -> OSStatus {
        let status = op(query(modern: true))
        #if os(macOS)
        if status == errSecMissingEntitlement { return op(query(modern: false)) }
        #endif
        return status
    }

    public static func read() -> String? {
        var data: Data?
        let status = attempt { base in
            var q = base
            q[kSecReturnData as String] = true
            q[kSecMatchLimit as String] = kSecMatchLimitOne
            var out: AnyObject?
            let s = SecItemCopyMatching(q as CFDictionary, &out)
            data = out as? Data
            return s
        }
        guard status == errSecSuccess, let data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    @discardableResult
    public static func save(_ token: String) -> Bool {
        let data = Data(token.utf8)
        return attempt { base in
            let update = SecItemUpdate(base as CFDictionary, [kSecValueData as String: data] as CFDictionary)
            guard update == errSecItemNotFound else { return update }
            var add = base
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            return SecItemAdd(add as CFDictionary, nil)
        } == errSecSuccess
    }

    public static func delete() {
        _ = attempt { SecItemDelete($0 as CFDictionary) }
    }
}
