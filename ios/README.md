# Odyssey — iPhone app

SwiftUI (iOS 17+) client for the Odyssey API, implementing the approved mobile design **2b**
(`design/README.md`). Contract: `docs/api-contract.md`.

```
ios/
├── OdysseyKit/        Swift package — everything testable, no UIKit / SwiftUI / GoogleMaps
│   ├── Sources/       models · APIClient · HoursLogic · Formatting (units, travel, naming) ·
│   │                  WallClock · PlannerModel (state machine) · CoreLocationProvider ·
│   │                  MapCamera · Radar
│   └── Tests/         Swift Testing suites
├── Odyssey/           the app target (SwiftUI views, Google Maps wrapper)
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
- **Time at the place** — "now", "today", daylight and every opening status use the time zone
  `/v1/context` gives for the place, not the phone's; a time the user sets is the clock there too.
  Until the zone is known the phone's clock stands in, and a search or plan in a typed place waits
  for it, at most three seconds. `PlannerModel.placeClockText` ("3:06 PM in Lisbon") is there when
  the two clocks differ.
- **Units: KM · MI** — segmented control in the top pill row when it fits the width, otherwise the
  leading control of the sheet's header row. First run follows the locale (US / UK → miles).
  Distances (m → km, or ft → mi) and the radius chip / slider / radar label all
  follow it (temperature does not — see °C · °F). Switching converts the radius to the nearest step and never triggers a search.
  Radius limits: 0.5–160 km / 0.3–100 mi.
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
  never raw coordinates — "Current location" if nothing is known. A device fix can be searched from
  at once; its name follows, and until then the pill says "Current location" as well.
- **Plan my day** — every result row has a checkbox (independent of focusing the row); the detail
  card's button toggles "Add to day" / "In your day ✓"; ticked venues get an accent ring on the
  map. Max 8 stops. "Plan my day · N" (enabled from 2) posts to `/v1/plans` from the user's real
  position with the planning time and travel mode. The plan view shows the headline, four tiles,
  a timeline of stop cards with leg lines and the return leg, and "Share plan", which makes a
  link (`POST /v1/plans/shared`) and hands it to the system share sheet. The link opens the plan
  in Odyssey for anyone who has it (Associated Domains, `/p/ID`) and on the website otherwise; it
  carries the stops and their times, never the starting point. The PDF is the website's. On the map the loop is drawn from `encodedPolyline` (decoder in
  OdysseyKit) or straight segments; badges show visiting order, other venues dim. Changing the
  travel mode or planning time marks the plan "out of date" with a Re-plan button — never
  refetched automatically. The selection survives time / unit / mode changes and is cleared by
  New request, a new search or a new location.
- **Venue detail** — under the status row: the address with a copy button (quiet "Address copied"
  toast), a "KNOWN FOR" block, and a "TRY" block whose chips carry a provenance line — "Praised in
  visitor reviews" when any item came from reviews, otherwise "Widely known". Each block is hidden
  when empty, the card body scrolls and the buttons stay pinned. Result rows are unchanged (60pt,
  no address). Plan stop cards repeat the address and compact "Known for …" / "Try …" lines, and
  the three fields travel with each stop to `/v1/plans`.
- **Change-location sheet** — opening it with a location already known resets nothing: it shows
  "● Current location", the place with its tag, "Change where you are?" and Cancel (also tap
  outside / swipe down). Only a successfully resolved new location clears results, selection and
  plan and recentres. A failed device retry is a toast. The first-run gate is unchanged and not
  dismissible.
- **12H · 24H** — in the time-setter sheet, next to Now. First run follows the device. One
  formatter (`Format.clock`) feeds every time on screen — pill, venue status and hours, sunset,
  the plan — and the DatePicker's locale is forced to the matching hour cycle. The wire stays
  24-hour; `/v1/venues/search`, `/v1/plans` and `/v1/plans/pdf` receive `timeFormat` for the times
  the API writes into its sentences.
- **°C · °F** — its own preference on the idle sheet's weather chip (`16° · Cloudy`), independent
  of KM · MI; first run follows the locale's region. Older stored preferences without these keys
  fall back to the locale defaults.
- **Radius to 160 km / 100 mi** — non-linear slider (`RadiusScale`: 0.1 below 5, 0.5 to 20, 1 to
  50, 5 above). The hint is walking time up to 5 km / 3 mi, driving time (50 km/h) when driving,
  otherwise nothing. The map zooms out when the radar outgrows the viewport.
- **About / Legal** — a quiet footer at the bottom of the idle sheet (10pt mono "About · Legal"
  plus the copyright line) opens one glass panel scrolled to the tapped section: About and privacy
  paragraphs, the disclaimer blocks, the attributions list and the copyright, with Close pinned
  and swipe-down to dismiss. The text comes from the unauthenticated `GET /v1/legal` — fetched at
  most once per launch, cached with its ETag in `UserDefaults`, revalidated with `If-None-Match`
  (a `304` keeps what is stored), and falling back to the stored copy, then to a copy compiled
  into `OdysseyKit`, so the panel works offline and never blocks launch. The text is drafted
  boilerplate, not lawyer-reviewed.
- **Re-centre button** — 44pt glass circle with the ring-dot mark, shown after panning away.

Preferences (radius, units, travel mode, clock format, temperature unit) live in `UserDefaults`.
No user data is stored on the phone: the
session token is memory-only and networking uses an ephemeral `URLSession`.

## App icon

`Odyssey/Resources/Assets.xcassets/AppIcon.appiconset/AppIcon.png` is rendered by
`swift scripts/make-icon.swift <output.png>` (CoreGraphics, no raster sources).
`Brand/odyssey-mark.svg` is the same mark as a vector — use it for the web favicon so every app
shares one icon.
