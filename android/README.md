# Odyssey — Android app

Kotlin and Jetpack Compose (Android 8 and later) client for the Odyssey API: the same planner,
group trips and shared plan links as the iPhone app, signing in with Apple or Google. Contract:
`docs/api-contract.md`. Design: Nocturne, `design/README.md`.

```
android/
├── core/        plain-JVM module, the Kotlin twin of ios/OdysseyKit: models, ApiClient,
│                hours and formatting, MapCamera, DayStore, PlannerModel, TripModel,
│                PlanLinkModel, and AppModel, which joins them.
│                No Android in it, so its tests run on any JVM in seconds.
├── app/         the Android app: Compose screens (one file each in ui/), Google Maps, fused
│                location, signing in with Google (Credential Manager) and Apple (a browser
│                tab), App Links, and the file the day is kept in
├── gradle/      version catalog (libs.versions.toml) and the wrapper
└── odyssey.example.properties
```

`:core` and `ios/OdysseyKit` are kept in step on purpose: the same models, the same state
machines and the same test cases, so the two apps cannot drift. A change to one is a change to
both.

## Prerequisites

- JDK 21 (`brew install openjdk@21`) and the Android SDK command-line tools
  (`brew install --cask android-commandlinetools`), or Android Studio, which brings both.
- Point `local.properties` (gitignored) at the SDK: `sdk.dir=/opt/homebrew/share/android-commandlinetools`.

## Run it

```bash
cd android
cp odyssey.example.properties odyssey.properties   # gitignored; the defaults run on mock data
./gradlew :app:installDebug                        # onto a running emulator or a phone
```

Start the API first (`docker compose up` in the repo root). The emulator reaches the Mac's
localhost at `10.0.2.2`, which is the default `apiBaseUrl`; with no API keys the API serves its
mock providers, so **the whole app runs with zero keys**, on a placeholder map. On a phone, point
`apiBaseUrl` at the Mac's LAN address (and add it to
`app/src/debug/res/xml/network_security_config.xml`, which allows plain HTTP to local addresses
in debug builds only) or at the live API.

On an emulator, give it a position while the app is looking for one:
`adb emu geo fix -9.1427 38.7104` (longitude first; that is Lisbon, where the mock data is).

## Tests

```bash
./gradlew :core:test                  # the ported OdysseyKit suites
./gradlew :app:testDebugUnitTest      # the real screens and the activity, without a device
./gradlew :app:lintDebug              # Android lint
```

CI runs all three, plus a debug build, on every pull request.

The screen tests run on the JVM (Robolectric) against answers recorded from the local API with its
mock providers (`app/src/test/resources/server/`). They show the placeholder map, so Google's map,
the browser tab of Apple's sign-in and the phone's own menus still want a look on a real phone.
To see every screen, let them save pictures, upright, on its side, with text twice as large and on
a tablet:

```bash
./gradlew :app:testDebugUnitTest --tests '*PicturesTest*' -PscreenPictures=/some/folder
```

## Keys and sign-in

All optional for local work. See `odyssey.example.properties`:

- `mapsApiKey` — a **Maps SDK for Android** key restricted to `com.eugenebednik.odyssey` and the
  SHA-1 fingerprints of the debug key, the upload key and Play's app signing key. Without it
  the app draws its own placeholder map.
- `googleWebClientId` — the **web** OAuth client ID, the one the API already lists in
  `GOOGLE_OAUTH_CLIENT_IDS`. Credential Manager asks Google for an ID token addressed to it.
  Google also requires an **Android** OAuth client for the package and each SHA-1, or it refuses
  the request; that client's ID is not used anywhere in the code.

- `appleServicesId` — Apple's name for the website, public, with the live one as its default. Apple
  has no kit for Android: the app opens Apple's page in a browser tab that hands the answer back to
  it (an Auth Tab, so an up-to-date Chrome). That works only once the website's `assetlinks.json`
  names this app's signing key, see below. Until then the button says so and points to Google.

Fingerprints: `./gradlew --no-configuration-cache :app:signingReport` for the debug and upload keys; Play Console → the
app → Test and release → App integrity → App signing for Play's own.

## Links into the app

`https://odyssey.eugenebednik.com/t/CODE` (a trip invite) and `/p/ID` (a shared plan) open the
app once the website's `/.well-known/assetlinks.json` names Play's app signing key. Set
`NUXT_APP_LINKS_ANDROID_CERT_SHA256` on the web deployment to that SHA-256 after the first upload.
`odyssey://t/CODE` and `odyssey://p/ID` work without it.

## Releasing

See `docs/play-store.md`.
