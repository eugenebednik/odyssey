import OdysseyKit
import SwiftUI
#if canImport(GoogleMaps)
import GoogleMaps
#endif

@main
struct OdysseyApp: App {
    @State private var model: PlannerModel

    init() {
        let config = AppConfig.shared
        #if canImport(GoogleMaps)
        if config.hasGoogleMapsKey {
            GMSServices.provideAPIKey(config.googleMapsKey)
        }
        #endif
        _model = State(initialValue: PlannerModel(
            api: APIClient(baseURL: config.apiBaseURL),
            locator: CoreLocationProvider()
        ))
    }

    var body: some Scene {
        WindowGroup {
            RootView(model: model)
                .preferredColorScheme(.dark)
                .tint(Theme.accent)
                // Layout is tuned to the 390pt mockup; very large sizes still scale, within reason.
                .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        }
    }
}
