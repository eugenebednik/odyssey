import Foundation
import Security

/// Where the sign-in token is kept between launches.
///
/// Anonymous session tokens stay in memory — there is nothing worth persisting about them — but
/// being signed out on every launch would make an account pointless, so that one token is
/// written down. It is a credential, so it goes in the keychain rather than UserDefaults:
/// encrypted at rest, and never in a backup.
public protocol AccountTokenStoring: Sendable {
    func read() -> String?
    func write(_ token: String?)
}

extension AccountTokenStoring {
    /// The keychain outlives the app, and whoever installs Odyssey next need not be who deleted it.
    /// So the first start after installing forgets a sign-in from before; UserDefaults go with the
    /// app, and say whether this is that start. Call it before the token is first read.
    public func forgetEarlierInstall(_ defaults: UserDefaults = .standard) {
        let key = "odyssey.installed"
        guard !defaults.bool(forKey: key) else { return }
        // An update of a version that did not leave this mark: it left something else.
        let isUpdate = defaults.dictionaryRepresentation().keys.contains { $0.hasPrefix("odyssey.") }
        defaults.set(true, forKey: key)
        if !isUpdate { write(nil) }
    }
}

public struct KeychainAccountTokenStore: AccountTokenStoring {
    private let service: String
    private let account: String

    public init(service: String = "com.eugenebednik.odyssey", account: String = "sign-in-token") {
        self.service = service
        self.account = account
    }

    private var query: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }

    public func read() -> String? {
        var lookup = query
        lookup[kSecReturnData as String] = true
        lookup[kSecMatchLimit as String] = kSecMatchLimitOne

        var item: CFTypeRef?
        guard SecItemCopyMatching(lookup as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data,
              let token = String(data: data, encoding: .utf8),
              !token.isEmpty
        else { return nil }

        return token
    }

    public func write(_ token: String?) {
        // Delete first, then add: SecItemUpdate needs a different shape for the two cases and
        // this is one path for both, including signing out.
        SecItemDelete(query as CFDictionary)

        guard let token, let data = token.data(using: .utf8) else { return }

        var insert = query
        insert[kSecValueData as String] = data
        // The token is only useful while someone is using the phone, and it should not travel
        // to a restored backup on another device.
        insert[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(insert as CFDictionary, nil)
    }
}

/// For tests and previews: nothing leaves the process.
public final class InMemoryAccountTokenStore: AccountTokenStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var token: String?

    public init(token: String? = nil) {
        self.token = token
    }

    public func read() -> String? {
        lock.withLock { token }
    }

    public func write(_ token: String?) {
        lock.withLock { self.token = token }
    }
}
