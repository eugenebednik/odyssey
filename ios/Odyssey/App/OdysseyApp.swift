import OdysseyKit
import SwiftUI
#if canImport(GoogleMaps)
import GoogleMaps
#endif

@main
struct OdysseyApp: App {
    @State private var model: PlannerModel
    @State private var legal: LegalModel

    init() {
        let config = AppConfig.shared
        #if canImport(GoogleMaps)
        if config.hasGoogleMapsKey {
            GMSServices.provideAPIKey(config.googleMapsKey)
        }
        #endif
        let api = APIClient(baseURL: config.apiBaseURL)
        _model = State(initialValue: PlannerModel(api: api, locator: CoreLocationProvider()))
        _legal = State(initialValue: LegalModel(api: api))
    }

    var body: some Scene {
        WindowGroup {
            RootView(model: model, legal: legal)
                .preferredColorScheme(.dark)
                .tint(Theme.accent)
                // Layout is tuned to the 390pt mockup; very large sizes still scale, within reason.
                .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        }
    }
}
