import OdysseyKit
import SwiftUI
#if canImport(GoogleMaps)
import GoogleMaps
#endif

@main
struct OdysseyApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var app: AppModel
    @State private var legal: LegalModel
    @State private var signIn: SignInFlow

    init() {
        let config = AppConfig.shared
        #if canImport(GoogleMaps)
        if config.hasGoogleMapsKey {
            GMSServices.provideAPIKey(config.googleMapsKey)
        }
        #endif
        KeychainAccountTokenStore().forgetEarlierInstall()
        let api = APIClient(baseURL: config.apiBaseURL)
        let app = AppModel(api: api, location: CoreLocationProvider())
        _app = State(initialValue: app)
        _legal = State(initialValue: LegalModel(api: api))
        _signIn = State(initialValue: SignInFlow(trips: app.trips, config: config))
    }

    var body: some Scene {
        WindowGroup {
            RootView(app: app, legal: legal, signIn: signIn)
                .preferredColorScheme(.dark)
                .tint(Theme.accentTextStrong)
                // Off the screen nothing uses the location. `inactive` is not off the screen: the
                // question about the location makes the app that too.
                .onChange(of: scenePhase, initial: true) { _, phase in
                    if phase == .active { app.cameOnScreen() }
                    if phase == .background { app.leftScreen() }
                }
                // A trip's or a day's link opens here rather than in the browser: through Associated
                // Domains for https://odyssey.eugenebednik.com/t/… and /p/…, and as odyssey://.
                .onOpenURL { app.open($0) }
        }
    }
}
