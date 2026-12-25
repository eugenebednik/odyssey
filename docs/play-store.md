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

Filled in on 2026-12-24 for the app *Odyssey: Day Planner* (en-US), saved and not sent for review.
What stands there, so that a change of the app can be held against it:

- **Privacy policy**: <https://odyssey.eugenebednik.com/privacy>.
- **Sign in details** (open): everything works without an account except starting a group trip. Google is
  the only sign-in in the Android app, and Play asks for an account its reviewers can use, so this needs
  a Google account made for that and nothing else. Its password goes into the form, never into this
  repository.
- **Ads**, **advertising ID**, **financial features**, **health**, **government app**: none. The merged
  manifest has no `AD_ID` permission.
- **Content rating** (IARC): people interact, with invited people only; the app shares the current position
  with other users; it shows online content. "References to illegal or recreational drugs": yes, in text,
  not the focus. Odyssey lists the real places somebody asks for and filters nothing, so a coffeeshop in
  Amsterdam can be among them. The result is Teen (ESRB) and PEGI 3. Filled in
  again on the evening of 24 December 2026, because people can now be blocked and reported. A chat would mean another one.
- **User-generated content** (names, the name of a trip, the day on it): whoever joins or starts a trip agrees to
  the Terms with the button they press for it; a person and the day can be reported, a person can be blocked, and
  whoever started the trip can remove anybody (`design/2026-12-three-steps/spec.md` § 17). What is wrong with the
  person who started the trip goes to our contact form.
- **Target audience** (open): 18 and over (no children's-policy obligations). Play opens this form only after
  *Sign in details*, and lets the finished *Data safety* form through only after this one.
- **Account deletion**: in the app (**Menu → Your account → Delete my account**) and at
  <https://odyssey.eugenebednik.com/delete-account>. The page has to name Odyssey, show the steps, and say
  what is deleted, what stays and for how long (`web/app/pages/delete-account.vue`). The form has the same
  address for deleting data without the account.

## 8. Data safety

Keep it in step with the App Store answers (`docs/app-store.md` § 5) and the privacy policy. "Shared" is
Google's word for anything another company gets for purposes of its own. That is true of Google Maps:
its terms make Google a controller of its own, not a company that works for us.

| Data | Collected | Shared | Optional | Why |
|---|---|---|---|---|
| Approximate and precise location | yes | yes | yes | App functionality |
| Name, email address, user IDs | yes | no | yes | App functionality, account management |
| In-app search history (the words of a search) | yes | yes | no | App functionality |
| Other user-generated content (trip names, the day of a trip, days sent as a link) | yes | no | yes | App functionality |
| Crash logs, diagnostics, app interactions, device IDs | yes | yes | no | Analytics |

- The last row is the Maps SDK for Android alone: Odyssey has nothing of the kind. Google lists what the
  SDK collects in its own Data safety guidance; read it again when the SDK is updated.
- The words of a search are passed on to answer it and not kept. A position of a group trip is one current
  position, overwritten, never a history, and erased at once when sharing is switched off, or within
  minutes after Odyssey was closed or the trip was over.
- **On the phone only, so not "collected"**: the places picked and the finished day, with where it
  starts, until the day after it.
- **Encrypted in transit**: yes. **Deletion**: yes, see § 7.
- **No** advertising, no analytics of our own, no tracking, no selling of data.

## 9. Store listing

Category *Travel & Local*; the public contact is the address in the listing and the website, without a
phone number. The icon and the feature graphic are in. Still to add:
at least two phone screenshots, from an Android phone or emulator. The texts are in the listing: change them there when the app changes.

## 10. Production

Once Google grants production access (§ 6), promote the release from the closed track to
production and submit it for review.
