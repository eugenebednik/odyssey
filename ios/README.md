# Odyssey — iPhone app

SwiftUI (iOS 17+) client for the Odyssey API, implementing the approved mobile design **2b**
(`design/README.md`). Contract: `docs/api-contract.md`.

```
ios/
├── OdysseyKit/        Swift package — everything testable, no UIKit / SwiftUI / GoogleMaps
│   ├── Sources/       models · APIClient · HoursLogic · Formatting (units, travel, naming) ·
│   │                  WallClock · PlannerModel (state machine) · MapCamera · Radar
│   └── Tests/         Swift Testing suites
├── Odyssey/           the app target (SwiftUI views, CoreLocation, Google Maps wrapper)
├── Brand/             odyssey-mark.svg — vector master of the icon (reusable as a favicon)
├── scripts/           test.sh · typecheck-app.sh · make-icon.swift
├── project.yml        XcodeGen spec (the .xcodeproj is generated, not committed)
└── Config.example.xcconfig
```

## Prerequisites

- **Full Xcode 16+** (App Store). The Command Line Tools alone can build and test `OdysseyKit`,
  but not the app: there is no iOS SDK, simulator or `xcodebuild` without Xcode.
  After installing: `sudo xcode-select -s /Applications/Xcode.app`.
- [XcodeGen](https://github.com/yonaskolb/XcodeGen): `brew install xcodegen`

## Run it

```bash
cd ios
cp Config.example.xcconfig Config.xcconfig   # gitignored; defaults work as-is
xcodegen                                      # → Odyssey.xcodeproj
open Odyssey.xcodeproj                        # scheme "Odyssey", any iPhone simulator, ⌘R
```

Start the API first (`docker compose up` in the repo root). The simulator shares the Mac's
network, so the default `API_BASE_URL` of `http://localhost:8080` just works, and with no API keys
the API serves its mock providers — **the whole app runs with zero keys**. On a real device, point
`API_BASE_URL` at your Mac's LAN address.

> `//` starts a comment in `.xcconfig` files, so URLs are written `http:/$()/localhost:8080`.

Plain HTTP is allowed **in Debug only** (`Info-Debug.plist`: `localhost` + local networking).
Release uses `Info.plist` with App Transport Security fully on, so production must be HTTPS.

To test the location gate in the simulator: *Features → Location → None* (gate appears), or
*Custom Location…* / *Apple* (device fix).

## Keys

| xcconfig key | Purpose |
|---|---|
| `API_BASE_URL` | Odyssey API base URL |
| `GMS_API_KEY` | Google Maps SDK for iOS key. Restrict it to bundle id `com.eugenebednik.odyssey`. **Empty → placeholder map.** |

The map is a real `GMSMapView` when a key is set: dark Nocturne JSON style, scroll + zoom gestures
on (rotate / tilt off), camera never locked. The radius `GMSCircle`, badge markers and the dashed
route `GMSPolyline` are geographic overlays. Above the map sit translucent SwiftUI layers with
hit-testing off, so pan / zoom always reach it: indigo bloom, accent grid, vignette, then the radar
and the "you are here" pin, positioned through `mapView.projection` on every camera change.
Without a key, `PlaceholderMap` stands in with the same behaviour (drag to pan, pinch to zoom, same
camera commands) so the app is usable in the simulator immediately.

**The radar is the search area.** It is centred on the user and geo-scaled — its edge equals the
search radius at any zoom (`projection.points(forMeters:at:)` on Google Maps, metres-per-point on
the placeholder) — with a mono radius label on its east edge. It resizes live while the radius
slider moves; there are no on-map drag handles.

Camera rules live in `OdysseyKit/MapCamera.swift` and are unit-tested: centre on the user when a
location is set · fit results + user after a search, inside padding for the top controls and the
current sheet height · re-centre button once the user pans away · reveal a selected venue only if
it is off-screen · slider previews and unit switches never move the camera.

## Tests

```bash
./scripts/test.sh            # OdysseyKit, Swift Testing — works with CLT-only or full Xcode
./scripts/typecheck-app.sh   # type-checks the SwiftUI sources against the macOS SDK (no Xcode needed)
```

With Xcode installed, plain `swift test --package-path OdysseyKit` works too, and the generated
project has an `OdysseyKitTests` target so ⌘U (or
`xcodebuild test -scheme Odyssey -destination 'platform=iOS Simulator,name=iPhone 16'`) runs the
same suites on the simulator.

`test.sh` exists because SwiftPM does not add the Command Line Tools' `Testing.framework` to its
search paths on its own; the script passes them explicitly.

## What was added beyond the mockups

- **Time setter** — a second glass pill beside the location pill shows the planning time in mono,
  tagged `device` (accent) or `set by you` (amber). It opens a glass sheet with date + time pickers,
  quick chips, live Weather / Daylight tiles and a **Now** ghost button. Moving the time re-derives
  every status on-device from `hours.today`; only a different *date* re-queries the API.
- **Units: KM · MI** — segmented control in the top pill row when it fits the width, otherwise the
  leading control of the sheet's header row. First run follows the locale (US / UK → miles).
  Distances (m → km, or ft → mi), radius chip / slider / radar label and weather (°C / °F) all
  follow it. Switching converts the radius to the nearest step and never triggers a search.
  Radius limits: 0.5–50 km / 0.3–30 mi, steps of 0.1 below 5 and 0.5 above.
- **Radius** — chip in the idle sheet (`◎ 2 km`) opens a glass sheet with a logarithmic slider.
  The radar follows live; on release the current query is re-run (debounced 400 ms, stale
  responses ignored) when results are showing.
- **WALK / DRIVE** — segmented control in the sheet header row and the detail card. After each
  search, and on every toggle, `POST /v1/travel-times` is called from the user's real position.
  Until it answers: `≈6 min` (straight-line) for walking, `…` for driving; `estimated` results keep
  the `≈`. Errors keep the fallback silently. **Directions** opens Google Maps from the user's
  position in the chosen mode.
- **"You are here" pin** — 30pt glass badge with the ring-dot glyph on a hairline stem ending in the
  pulsing white dot; always above the radar layers.
- **Location naming** — the top pill shows the place name, or `LAT 42.2076 · LNG -83.3608` in mono
  when the fix could not be named. The sheet, the results header and the "Locating you · …" step
  show the town / city (`city` from the API; for a manual location: label → city → typed text) and
  never raw coordinates — "Current location" if nothing is known.
- **Re-centre button** — 44pt glass circle with the ring-dot mark, shown after panning away.

Preferences (radius, units, travel mode) live in `UserDefaults`. No user data is stored: the
session token is memory-only and networking uses an ephemeral `URLSession`.

## App icon

`Odyssey/Resources/Assets.xcassets/AppIcon.appiconset/AppIcon.png` is rendered by
`swift scripts/make-icon.swift <output.png>` (CoreGraphics, no raster sources).
`Brand/odyssey-mark.svg` is the same mark as a vector — use it for the web favicon so every app
shares one icon.
