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
    @State private var links: PlanLinkModel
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
        _links = State(initialValue: PlanLinkModel(api: api))
    }

    var body: some Scene {
        WindowGroup {
            RootView(model: model, legal: legal, trips: trips, links: links, onSignIn: signIn)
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
                // A tapped trip or plan link opens here rather than in the browser: through
                // Associated Domains for https://odyssey.eugenebednik.com/t/… and /p/…, and
                // through the odyssey:// scheme.
                .onOpenURL { url in
                    switch AppLink(url: url) {
                    case .trip(let code): Task { await trips.open(code: code) }
                    case .plan(let id): Task { await links.open(id: id) }
                    case nil: break
                    }
                }
        }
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
