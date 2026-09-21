import Foundation

/// Build-time configuration, injected through Config.xcconfig → Info.plist.
struct AppConfig {
    static let shared = AppConfig(bundle: .main)

    let apiBaseURL: URL
    /// Empty when no key is configured — the app then uses the built-in placeholder map.
    let googleMapsKey: String

    init(bundle: Bundle) {
        let rawURL = (bundle.object(forInfoDictionaryKey: "APIBaseURL") as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
        apiBaseURL = URL(string: rawURL).flatMap { $0.scheme == nil ? nil : $0 } ?? URL(string: "http://localhost:8080")!

        let key = (bundle.object(forInfoDictionaryKey: "GMSApiKey") as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
        // An unexpanded `$(GMS_API_KEY)` means the xcconfig was never set up.
        googleMapsKey = key.hasPrefix("$(") ? "" : key
    }

    var hasGoogleMapsKey: Bool { !googleMapsKey.isEmpty }
}
