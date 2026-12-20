import OdysseyKit
import SwiftUI
#if canImport(GoogleMaps)
import GoogleMaps
#endif

@main
struct OdysseyApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var model: PlannerModel
    @State private var legal: LegalModel
    @State private var trips: TripModel
    private let google: GoogleSignIn

    init() {
        let config = AppConfig.shared
        google = GoogleSignIn(clientID: config.googleClientID)
        #if canImport(GoogleMaps)
        if config.hasGoogleMapsKey {
            GMSServices.provideAPIKey(config.googleMapsKey)
        }
        #endif
        let api = APIClient(baseURL: config.apiBaseURL)
        _model = State(initialValue: PlannerModel(api: api, locator: CoreLocationProvider()))
        _legal = State(initialValue: LegalModel(api: api))
        _trips = State(initialValue: TripModel(api: api, watcher: CoreLocationWatcher()))
    }

    var body: some Scene {
        WindowGroup {
            RootView(model: model, legal: legal, trips: trips, onSignIn: signIn)
                .preferredColorScheme(.dark)
                .tint(Theme.accent)
                // Layout is tuned to the 390pt mockup; very large sizes still scale, within reason.
                .dynamicTypeSize(...DynamicTypeSize.accessibility1)
                .task { await trips.restore() }
                // Sharing runs only while Odyssey is on screen. Backgrounding stops the device
                // reporting without withdrawing consent — the position already sent ages out on
                // its own — which is what lets the policy say "only while the app is open".
                .onChange(of: scenePhase) { _, phase in
                    if phase != .active { trips.stopWatching() }
                }
                // A tapped invite link opens the trip rather than the App Store.
                .onOpenURL { url in
                    guard let code = Self.tripCode(from: url) else { return }
                    Task { await trips.open(code: code) }
                }
        }
    }

    /// A trip code out of either shape of link.
    ///
    /// `https://odyssey.eugenebednik.com/t/CODE` is what the apps hand out, and it reaches here only
    /// with Associated Domains — an entitlement not set up yet. Until then `odyssey://t/CODE` is
    /// the route that works, so both are accepted.
    static func tripCode(from url: URL) -> String? {
        if url.scheme == "odyssey" {
            // odyssey://t/CODE puts "t" in the host and the code in the path.
            let parts = ([url.host] + url.pathComponents).compactMap { $0 }.filter { $0 != "/" }
            guard parts.count == 2, parts[0] == "t", !parts[1].isEmpty else { return nil }
            return parts[1]
        }

        let parts = url.pathComponents.filter { $0 != "/" }
        guard parts.count == 2, parts[0] == "t", !parts[1].isEmpty else { return nil }
        return parts[1]
    }

    private func signIn(_ choice: SignInChoice) {
        switch choice {
        case .google:
            Task {
                do {
                    let idToken = try await google.signIn(presentingFrom: nil)
                    await trips.signIn(provider: "google", idToken: idToken, name: nil)
                } catch GoogleSignIn.Failure.cancelled {
                    // Backing out of the sheet is not an error worth shouting about.
                } catch {
                    trips.reportSignInProblem()
                }
            }
        case .apple(.signedIn(let idToken, let name)):
            Task { await trips.signIn(provider: "apple", idToken: idToken, name: name) }
        case .apple(.cancelled):
            break
        case .apple(.failed):
            trips.reportSignInProblem("Could not sign in with Apple. Try again.")
        }
    }
}
