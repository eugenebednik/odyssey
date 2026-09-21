// swift-tools-version: 6.0
import PackageDescription

// Everything testable lives here: models, API client, hours logic, formatting and the
// planner state machine. No UIKit / SwiftUI / GoogleMaps, so it builds and tests from the CLI.
let package = Package(
    name: "OdysseyKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "OdysseyKit", targets: ["OdysseyKit"]),
    ],
    targets: [
        .target(name: "OdysseyKit"),
        .testTarget(name: "OdysseyKitTests", dependencies: ["OdysseyKit"]),
    ],
    swiftLanguageModes: [.v6]
)
