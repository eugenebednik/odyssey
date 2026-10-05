import Foundation

/// Build-time configuration, injected through Config.xcconfig → Info.plist.
struct AppConfig {
    static let shared = AppConfig(bundle: .main)

    let apiBaseURL: URL
    /// Empty when no key is configured — the app then uses the built-in placeholder map.
    let googleMapsKey: String

    init(bundle: Bundle) {
        self.bundle = bundle
        let rawURL = (bundle.object(forInfoDictionaryKey: "APIBaseURL") as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
        apiBaseURL = URL(string: rawURL).flatMap { $0.scheme == nil ? nil : $0 } ?? URL(string: "http://localhost:8080")!

        let key = (bundle.object(forInfoDictionaryKey: "GMSApiKey") as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
        // An unexpanded `$(GMS_API_KEY)` means the xcconfig was never set up.
        googleMapsKey = key.hasPrefix("$(") ? "" : key
    }

    var hasGoogleMapsKey: Bool { !googleMapsKey.isEmpty }

    /// The Google OAuth client for the iPhone app. Public by design — it names the app asking
    /// for a sign-in, and the API checks the same value again as the token's audience — so it
    /// travels in the xcconfig like the rest, not in a secret store.
    var googleClientID: String { Self.value("GoogleClientID", in: bundle) }

    private let bundle: Bundle

    private static func value(_ key: String, in bundle: Bundle) -> String {
        let raw = (bundle.object(forInfoDictionaryKey: key) as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
        // An unexpanded `$(…)` means the xcconfig was never filled in.
        return raw.hasPrefix("$(") ? "" : raw
    }
}
