# Getting Odyssey onto Google Play

The Android twin of `docs/app-store.md`. The developer account is a **personal** account (it
started as an organization account and was switched on 2026-12-20). A new personal account has
two requirements an organization account does not:

- **A real Android phone, once.** Play Console asks the owner to verify access to a physical,
  non-rooted phone on Android 10 or newer (§ 1). An emulator does not count.
- **A closed test before production.** At least 12 testers opted in for 14 days in a row before
  the app can be published to everyone (§ 6). Internal testing does not count towards it.

## 1. Verify a phone

Play Console → Home → *Verify that you have access to an Android mobile device* → View details.
Scan the QR code with the phone, which installs the Play Console app; sign in there with the
Google account that owns the developer account, choose the account and tap **Verify**. It takes
about a minute. The phone does not have to stay linked: on a borrowed one, remove the Google
account and the Play Console app afterwards. Google may ask again later, on any phone.

## 2. The app record

Play Console → **Create app**: name *Odyssey*, default language English (United Kingdom), *App*,
*Free*. Accept the declarations (the Play policies and US export laws are yours to accept).

## 3. Keys: upload key and Play App Signing

- Leave **Play App Signing** on. Google keeps the key that signs what people install; we keep
  an **upload key**, which only proves an upload came from us and can be reset through Google
  if it is ever lost.
- Make the upload key once, outside the repository, and keep it (and its password) in the
  password manager:
  `keytool -genkeypair -v -keystore ~/odyssey-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000`
- Put its path and passwords in `android/odyssey.properties` (`uploadStoreFile`…), never in git.
- Its fingerprints: `./gradlew --no-configuration-cache :app:signingReport` (variant *release*).

## 4. Google Cloud: sign-in and maps

In the same Google Cloud project as the web client:

- **OAuth client, Android type**: package `com.eugenebednik.odyssey`, and one client per SHA-1:
  the debug key, the upload key and Play's app signing key (Play Console → App integrity). The
  app never uses this client's ID; Google just refuses sign-in from an app it does not know.
- **Maps SDK for Android**: enable it, and make an API key restricted to *Android apps*, with one
  row per SHA-1 and the same package. Put it in `mapsApiKey`. A missing row shows as a blank map
  (the Google logo and no streets) and "Authorization failure" in `adb logcat`; the log line
  after it names the SHA-1 the app sent.

## 5. Build and upload

```bash
cd android
ODYSSEY_VERSION_CODE=1 ./gradlew :app:bundleRelease   # → app/build/outputs/bundle/release/app-release.aab
```

Release builds talk to the live API (`https://odyssey-planner-api.fly.dev`) whatever
`apiBaseUrl` says; that setting is for test builds. `versionCode` must go up with every upload.
Upload the `.aab` under **Test and release → Testing → Internal testing → Create new release**.

After the first upload, copy Play's **app signing** SHA-256 into the web deployment's
`NUXT_APP_LINKS_ANDROID_CERT_SHA256`, so trip and plan links open the app.

## 6. Testing: internal first, then the closed test

**Internal testing** is Android's TestFlight: up to 100 testers, builds available within
minutes, no review. Add testers by email list, then share the opt-in link from the track's
*Testers* tab. Each tester opens it once on the phone, accepts, and installs from Play.

**The closed test** is what opens production to a personal account:

- Create a closed testing track, add the same build and a list of testers, and send them its
  opt-in link. Each tester needs an Android phone and a Google account; iPhone users cannot count.
- At least **12 testers** must stay opted in for **14 days in a row**. The days count from when
  the twelfth joins, and someone leaving can drop the count below 12, so recruit a few spare.
- Production access is not automatic: after the 14 days, apply from the Dashboard. Google asks
  questions about how the test went and answers by email, usually within a week.

Google's rules: [testing requirements for new personal accounts](https://support.google.com/googleplay/android-developer/answer/14151465)
and [device verification](https://support.google.com/googleplay/android-developer/answer/14316361).

## 7. App content (Policy → App content)

- **Privacy policy**: <https://odyssey.eugenebednik.com/privacy>.
- **App access**: everything works without an account except starting a group trip. Say so; reviewers
  can sign in with any Google account. Google is the only sign-in in the Android app.
- **Ads**: none.
- **Content rating**: the questionnaire; nothing objectionable. Location sharing between
  consenting people is declared as such.
- **Target audience**: 18 and over is simplest (no children's-policy obligations).
- **Account deletion**: Play asks for an in-app path (**Menu → Your account → Delete my account**)
  **and** a web address where people can do it without the app: <https://odyssey.eugenebednik.com/>,
  the same path in its Menu, signed in with the same Google account. For whoever cannot sign in any
  more there is the contact form, <https://eugenebednik.com/#contact>, which the privacy policy names.

## 8. Data safety

Keep it identical to the App Store answers (`docs/app-store.md` § 5) and the privacy policy:

- **Location — precise and approximate**: collected, App functionality, optional (a place can be
  typed instead). Not shared. For a group trip member it is stored as one current position,
  overwritten, never a history, and erased when the trip is over.
- **Personal info — name, email address, user IDs**: collected on sign-in, Account management
  and App functionality, optional.
- **App activity — other user-generated content**: trip names, a trip's shared plan and days sent as a
  link (30 days). App functionality.
- **On the phone only, so not "collected"**: the places picked and the finished day, with where it
  starts, until the day after it.
- **Encrypted in transit**: yes. **Deletion**: yes, in the app and on request.
- **Third-party SDKs**: Google's own Data safety guidance for the Maps SDK for Android and for
  Google Play services sign-in lists what they collect; copy those entries in. Re-check when the
  SDKs are updated.
- **No** advertising, analytics, tracking or selling of data.

## 9. Store listing

Short description (80 characters), full description (the App Store text works), a 512 × 512
icon, a 1024 × 500 feature graphic, and at least two phone screenshots. Category: *Travel &
Local*.

## 10. Production

Once Google grants production access (§ 6), promote the release from the closed track to
production and submit it for review.
