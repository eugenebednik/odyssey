# Odyssey — iPhone app

SwiftUI (iOS 17+) client for the Odyssey API, for iPhone and iPad. What it does and every word on
its screens: `design/2026-12-three-steps/spec.md`. How it looks: Nocturne, `design/README.md`.
Contract: `docs/api-contract.md`.

```
ios/
├── OdysseyKit/        Swift package — everything testable, no UIKit / SwiftUI / GoogleMaps
│   ├── Sources/       models · APIClient · HoursLogic · Formatting · DayStore · PlannerModel,
│   │                  TripModel and PlanLinkModel (the state machines) · AppModel, which joins
│   │                  them · MapScene and MapCamera
│   └── Tests/         Swift Testing suites
├── Odyssey/           the app target: the screens (Views/), the map (Map/), signing in (Services/)
├── Brand/             odyssey-mark.svg — vector master of the icon (reusable as a favicon)
├── scripts/           test.sh · typecheck-app.sh · make-icon.swift
├── project.yml        XcodeGen spec (the .xcodeproj is generated, not committed)
└── Config.example.xcconfig
```

## Prerequisites

- **Full Xcode** (App Store; last checked with 27). The Command Line Tools alone can build and test `OdysseyKit`,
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

The location is asked for at the first search, never before. In the simulator, *Features → Location →
Custom Location…* gives it one, and *None* shows what happens without: it goes on looking, and
"Type a place instead" is there the whole time.

## Keys

| xcconfig key | Purpose |
|---|---|
| `API_BASE_URL` | Odyssey API base URL |
| `GMS_API_KEY` | Google Maps SDK for iOS key. Restrict it to bundle id `com.eugenebednik.odyssey`. **Empty → placeholder map.** |

The map is a real `GMSMapView` when a key is set: dark Nocturne style, to be dragged and pinched
(rotate and tilt off). Without a key `PlaceholderMap` stands in with the same behaviour. Both draw
the same `MapScene` from the kit, so what is on the map is tested without a map: the pins with their
numbers and, where they fit, names; how far the search reaches; the way of a day; the people of a
trip.

When the map moves by itself is decided in `OdysseyKit/MapCamera.swift` and is tested too: to a new
place, to the results, to a new day, and to a place that was opened and cannot be seen. Never while
somebody is only looking around; then the re-centre button appears.

## Tests

```bash
./scripts/test.sh            # OdysseyKit, Swift Testing — works with CLT-only or full Xcode
./scripts/typecheck-app.sh   # type-checks the SwiftUI sources against the macOS SDK (no Xcode needed)
```

With Xcode installed, plain `swift test --package-path OdysseyKit` works too. The generated project
has no test target: the suites are the package's.

`android/core` is the twin of `OdysseyKit`: the same state machines and the same test names. A
change to one is a change to both, and where the website has the same rule, to all three.

`test.sh` exists because SwiftPM does not add the Command Line Tools' `Testing.framework` to its
search paths on its own; the script passes them explicitly.

## How it works

One thing at a time: **Say it**, **Pick places**, **Your day**. A bar at the top shows the step, one
button at the bottom is the next thing to do, and the map lies behind.

- **Where, When, How far** are three cells with a sheet each. How far is a time on foot or by car
  (`Reach`), not a distance. Distances in km or miles, 12 or 24 hours, °C or °F are in the Menu and
  follow the phone until somebody chooses.
- **Time at the place** — "now", "today" and every opening status use the time zone
  `/v1/context` gives for the place, not the phone's; a time somebody chooses is the clock there
  too. Until the zone is known the phone's clock stands in, and a search or plan in a typed place
  waits for it, at most three seconds. So does a day that is sent to a group.
- **Nothing is lost by a failure** — while something is looked for or planned, and when that fails,
  the old list or the old day stays. Taking something away can be undone. A request that was cut
  off because the app went to the background is asked again when it is back.
- **A day is worked out anew at every change** (order, stay, walk or drive, another time), and its
  start is the only thing that is never sent along with a day somebody shares.
- **Group trips** (`/t/CODE`) and **days sent as a link** (`/p/ID`) open in the app through
  Associated Domains, for people without an account too. A trip that was open is found again when
  Odyssey is opened again. Showing yourself on the map never starts by itself, and ends when the
  app is closed and at the moment the trip is over, wherever the phone is and with or without a signal.
  Opening another trip, or signing out, takes you off the map of the one before.
- **Signing in** (Apple or Google) is needed only to start a group trip. Deleting the account:
  Menu, *Delete my account*.
- **Texts** — about, privacy, cookies and terms come from `GET /v1/legal`, at most once per launch,
  revalidated with their ETag. The copy built into `OdysseyKit` stands in until then, and whenever
  the other one is older (`updated`).

### What stays on the phone

| What | Where | How long |
|---|---|---|
| The day on screen, with the places picked and its start | one file in Application Support, `day.json`: readable only while the phone is unlocked, not in backups | until the day after it, or *Clear my day*, or signing out |
| Passes of group trips, and code, name and end of the trip opened last | `UserDefaults` | until the trip is left or deleted, 30 days after its last day |
| The trip that was just left, to open it again | `UserDefaults` | until the next trip |
| The sign-in | keychain, this device only | until signing out; one from an earlier install is forgotten |
| Units, clock, °C or °F, how far | `UserDefaults` | until the app is deleted |
| The texts | `UserDefaults` | until there are newer ones |

Searches, results and the position are only in memory. The session token is too, and networking
uses an ephemeral `URLSession`: no cookies and no cache on disk.

## App icon

`Odyssey/Resources/Assets.xcassets/AppIcon.appiconset/AppIcon.png` is rendered by
`swift scripts/make-icon.swift <output.png>` (CoreGraphics, no raster sources).
`Brand/odyssey-mark.svg` is the same mark as a vector — use it for the web favicon so every app
shares one icon.
