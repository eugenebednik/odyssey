# Getting Odyssey onto Google Play

The Android twin of `docs/app-store.md`. The developer account is an **organization** account
(registered with a D-U-N-S number), so the "12 testers for 14 days" closed test that personal
accounts need before production does not apply.

## 1. The app record

Play Console → **Create app**: name *Odyssey*, default language English (United Kingdom), *App*,
*Free*. Accept the declarations (the Play policies and US export laws are yours to accept).

## 2. Keys: upload key and Play App Signing

- Leave **Play App Signing** on. Google keeps the key that signs what people install; we keep
  an **upload key**, which only proves an upload came from us and can be reset through Google
  if it is ever lost.
- Make the upload key once, outside the repository, and keep it (and its password) in the
  password manager:
  `keytool -genkeypair -v -keystore ~/odyssey-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000`
- Put its path and passwords in `android/odyssey.properties` (`uploadStoreFile`…), never in git.

## 3. Google Cloud: sign-in and maps

In the same Google Cloud project as the web client:

- **OAuth client, Android type**: package `com.eugenebednik.odyssey`, and one client per SHA-1:
  the debug key, the upload key and Play's app signing key (Play Console → App integrity). The
  app never uses this client's ID; Google just refuses sign-in from an app it does not know.
- **Maps SDK for Android**: enable it, and make an API key restricted to *Android apps* with the
  same package and SHA-1s. Put it in `mapsApiKey`.

## 4. Build and upload

```bash
cd android
ODYSSEY_VERSION_CODE=1 ./gradlew :app:bundleRelease   # → app/build/outputs/bundle/release/app-release.aab
```

Release builds talk to the live API (`https://odyssey-planner-api.fly.dev`) whatever
`apiBaseUrl` says; that setting is for test builds. `versionCode` must go up with every upload. Upload the `.aab` under **Test and release →
Testing → Internal testing → Create new release**.

After the first upload, copy Play's **app signing** SHA-256 into the web deployment's
`NUXT_APP_LINKS_ANDROID_CERT_SHA256`, so trip and plan links open the app.

## 5. Internal testing

Internal testing is Android's TestFlight: up to 100 testers, builds available within minutes, no
review. Add testers by email list, then share the opt-in link from the track's *Testers* tab.
Each tester opens it once on the phone, accepts, and installs from Play.

## 6. App content (Policy → App content)

- **Privacy policy**: <https://odyssey.eugenebednik.com/privacy>.
- **App access**: everything works without an account except hosting a group trip and saving a
  plan. Say so; reviewers can sign in with any Google account.
- **Ads**: none.
- **Content rating**: the questionnaire; nothing objectionable. Location sharing between
  consenting people is declared as such.
- **Target audience**: 18 and over is simplest (no children's-policy obligations).
- **Account deletion**: Play asks for an in-app path (Group trip → Delete account) **and** a web
  address where people can ask without the app. Until the website has its own button, give the
  privacy policy's contact form, <https://eugenebednik.com/#contact>, which the policy already
  names for every privacy request.

## 7. Data safety

Keep it identical to the App Store answers (`docs/app-store.md` § 5) and the privacy policy:

- **Location — precise and approximate**: collected, App functionality, optional (a place can be
  typed instead). Not shared. For a group trip member it is stored as one current position,
  overwritten, never a history.
- **Personal info — name, email address, user IDs**: collected on sign-in, Account management
  and App functionality, optional.
- **App activity — other user-generated content**: saved plans, trip names, a trip's shared plan
  and plans shared as a link (30 days). App functionality.
- **Encrypted in transit**: yes. **Deletion**: yes, in the app and on request.
- **Third-party SDKs**: Google's own Data safety guidance for the Maps SDK for Android and for
  Google Play services sign-in lists what they collect; copy those entries in. Re-check when the
  SDKs are updated.
- **No** advertising, analytics, tracking or selling of data.

## 8. Store listing

Short description (80 characters), full description (the App Store text works), a 512 × 512
icon, a 1024 × 500 feature graphic, and at least two phone screenshots. Category: *Travel &
Local*.

## 9. Production

When internal testing is happy: promote the release to production (or a closed or open track
first) and submit for review.
