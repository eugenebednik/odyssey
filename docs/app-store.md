# Getting Odyssey onto the App Store

Written on 2026-10-05, updated 2026-12-23 for the three-step app. The three things that would have
failed review on their own (§ 4) are all built and switched on.

Order matters: the enrolment unblocks everything else.

---

## 1. Enrol in the Apple Developer Program — $99/year

**Done 2026-12-20** (individual, team `22NA7AQ45D`).

<https://developer.apple.com/programs/enroll/>

Everything below needs this. A free Apple ID can install a build on your own device for seven
days and nothing more: no App Store, no TestFlight, no Sign in with Apple, no Associated Domains.

Enrol as an **individual** unless Odyssey is a registered company. An organisation enrolment
needs a D-U-N-S number and takes longer. The App Store will show your legal name as the seller
either way, which is worth knowing before you choose.

Expect a day or two for approval.

## 2. Identifiers and capabilities

<https://developer.apple.com/account/resources/identifiers/list>

The bundle id is already `com.eugenebednik.odyssey`. Open it and enable:

- **Sign in with Apple** — see § 4 A; it is not optional for us
- **Associated Domains** — so `https://odyssey.eugenebednik.com/t/CODE` (a trip) and `/p/ID` (a
  shared plan) open the app instead of Safari. The entitlement is in `Odyssey.entitlements`, and
  automatic signing turns the capability on for the App ID the first time a build asks for it.

Then finish `docs/sign-in-setup.md` §1 — the Services ID and the App ID capability — and set
`APPLE_CLIENT_IDS` on Fly.

The website serves the other half, `https://odyssey.eugenebednik.com/.well-known/apple-app-site-association`
(`web/server/routes/.well-known/`), naming `22NA7AQ45D.com.eugenebednik.odyssey` with `/t/*` and
`/p/*`, as `application/json` with no redirect. iOS reads it through Apple's CDN when the app is
installed, so a phone that installed the app before the website served it picks it up on the next
install or update. Check it with `curl -i` on that URL after a web deploy.

## 3. App Store Connect record

<https://appstoreconnect.apple.com> → Apps → **+**

| Field | Value |
|---|---|
| Platform | iOS |
| Name | Odyssey (must be unique across the store — check early, it is first-come) |
| Primary language | English |
| Bundle ID | `com.eugenebednik.odyssey` |
| SKU | anything private, e.g. `odyssey-001` |

If "Odyssey" is taken, the store name can differ from the name on the home screen
(`CFBundleDisplayName`), so you have room to manoeuvre.

## 4. The four things that would fail review

### A. Sign in with Apple is mandatory — done

Guideline **4.8**. An app offering a third-party sign-in — we offer Google — must also offer
Sign in with Apple. The iPhone app has it (added 2026-12-20): the system button, above Google's
and the same size. `APPLE_CLIENT_IDS` is set on Fly (`docs/sign-in-setup.md` § 3). The Android app has
no Sign in with Apple; that is not Apple's concern.

Apple also asks apps that delete such an account to revoke the person's tokens. Odyssey does: whoever
deletes their account confirms once more at Apple, and the code that comes of it is exchanged and
revoked at once; nothing of it is kept. **This needs a private key on Fly before the app is
submitted** (`docs/sign-in-setup.md` § 1). Without it the account is deleted all the same, and the
person reads how to take Odyssey off their list at Apple.

### B. The app must let people delete their account — done

Guideline **5.1.1(v)**. An app that creates an account must offer deletion *inside the app* —
not a web page, not an email. `DELETE /v1/me` erases the account, the trips it started with
everyone's positions inside them, and the person's name and last position in the trips they joined,
also in those joined on this phone before signing in: the app sends the passes it holds along.
On the iPhone: **Menu** (top right) → **Your account** → **Delete my account**, which asks first and
says what goes. That is what review checks. The website has the same, in the same place.

### C. A privacy manifest is required — done

`ios/Odyssey/Resources/PrivacyInfo.xcprivacy`, added 2026-12-20. Without it an upload fails
automated validation (the app uses UserDefaults). It declares:

- **UserDefaults** — reason `CA92.1` (app's own data): preferences, trip passes, the last trip, the
  legal text. The day itself is a file in the app's private folder, left out of backups.
- **Precise location** — collected, linked to identity (a trip member's position sits beside
  their name), App Functionality, not tracking.
- **Name**, **Email address**, **User ID** (the sign-in provider's account id) — collected when
  signing in, linked, App Functionality.
- **Other user content** — trip names, a trip's shared day plan, and a day sent as a link (kept 30
  days and tied to no account, but the category is already declared as linked, which covers it).
  Linked, App Functionality.
- **No tracking**: `NSPrivacyTracking` is `false` and there are no tracking domains.

The Google Maps SDK ships its own manifest inside its bundle; Xcode merges the two.

### D. People who write things others see — done

Guideline **1.2**. In a group trip others see the name somebody typed, the name of the trip and the day on it.
A person and the day can be reported to whoever started the trip, a person can be blocked by everybody for
themselves, and removed by whoever started the trip. The Terms say what is not allowed, and joining or
starting a trip agrees to them. For everything else, and for trouble with the person who started the trip,
the app leads to the contact form.

## 5. App privacy answers

Filled in on 2026-12-24 as below, saved and **not published** (the *Publish* button on that page is
separate from submitting the app, and is needed before it). App Store Connect asks the same
questions again in a form. Answer them consistently with the
manifest and with `docs/` — the privacy policy at <https://odyssey.eugenebednik.com/privacy> is the
thing to keep them honest against:

- **Precise location** — collected, linked to the user, App Functionality. Not used for tracking. It is
  the current position of a member of a group trip who switched sharing on. Planning sends a position
  too, but only to answer that one question; nothing of it is kept with a person.
- **Email, name, user ID** — collected on sign-in, linked, App Functionality.
- **Other user content** — trip names, a trip's day and a day sent as a link, linked, App Functionality.
- **Search history** — the words of a search, not linked, App Functionality. We do not keep them; the
  services that answer a search may for a while. Google Play's form says the same.
- **What the Google Maps SDK collects** — the form covers third-party SDKs too. Its own manifest
  (`GoogleMaps.bundle/PrivacyInfo.xcprivacy` in the built app) declares, for Analytics: crash
  data, performance data and product interaction (not linked), and a device ID and "other data"
  (linked; the device ID also for App Functionality). None of it is tracking. Re-read that file
  when the SDK is updated, and see Xcode → Organizer → the archive → *Generate Privacy Report*.
- **Not collected**: contacts, photos, browsing history, advertising identifiers, purchases.
- **Tracking**: no.

The honest shape of it:

- **On our servers**: planning stores nothing. Signing in stores an account (the provider's id, a name,
  an email address if there is one). A group trip stores the names of its members, the *current*
  position of those who share it — overwritten, never a history, and erased at once when sharing is switched
  off, or within minutes after Odyssey was closed or the trip was over — and one day plan, until 30
  days after the trip's last day. A day sent as a link is kept for 30 days without where it starts.
- **On the phone only**: the places picked and the finished day, with where it starts, until the day
  after it. Apple's form asks about data that leaves the phone, so this is not "collected"; the
  privacy policy describes it all the same.

## 6. Metadata you have to produce

All of it was filled in on 2026-12-24 for version 1.0 and saved, not submitted:

- **Screenshots** — App Store Connect now requires the *medium* iPhone (6.3", 1206 × 2622) and the 13" iPad
  (2752 × 2064); the large iPhone (6.9", 1320 × 2868) is optional and has its own set. The simulator can
  take them (`xcrun simctl io <device> screenshot`). They show the three steps (Say it, Pick places, Your
  day), the group trip and sending a day. Take them again when those screens change.
- **Description, keywords, subtitle** — in the form; change them there when the app changes.
- **Price and countries** — free, everywhere but mainland China, which asks for a security assessment and
  a declaration of AI-generated content first.
- **Support URL** — required. A page that exists and can receive messages: the contact form at
  <https://eugenebednik.com/#contact>, which the privacy policy already names.
- **Privacy policy URL** — <https://odyssey.eugenebednik.com/privacy>.
- **Age rating** — a questionnaire, which came out at 13+: location sharing, and a mention of alcohol,
  tobacco or drugs now and then, because Odyssey lists the real places somebody asks for.
- **Still open** — the build (its version has to be 1.0 like the record), the name, phone number and
  email address for the reviewer, and the trader status for the EU. The last two are for the account
  holder to give.
- **Category** — Travel, with Navigation as secondary.

## 7. Notes for the reviewer

Put these in **App Review Information → Notes**, or the app comes back:

- Starting a group trip needs an account, and sign-in is Apple/Google only. Everything else, joining a
  trip included, works without. Give the reviewer a **demo
  account**, or state plainly that Sign in with Apple works and they can use their own.
- Deleting the account: Menu (top right) → Your account → Delete my account.
- Explain that location sharing is **opt-in per trip**, foreground-only, that switching it off erases
  the position, and that it stops by itself for everyone when the trip is over.
- If the reviewer cannot see the feature without a second device, say so and describe it. A trip
  with one member looks like it does nothing.

## 8. Build and upload: Xcode Cloud

TestFlight builds come from Xcode Cloud (App Store Connect → Xcode Cloud → Odyssey → Workflows →
Default), set up on 2026-12-21:

- **Start conditions**: *Branch Changes* on `main`, limited under *Files and Folders* to the
  `ios` folder, so merges that touch only Android, the API or the website do not start iPhone
  builds; and *Manual Start*, for **Start Build**.
- **Action**: *Archive*, iOS, scheme `Odyssey`, distribution preparation *TestFlight and App
  Store*. The "internal testing only" choice makes builds that can never be submitted.
- **Post-actions**: *TestFlight Internal Testing* (the internal group: no review, ready within
  minutes) and *TestFlight External Testing* (the external group: each build goes to beta review
  first).

From **Start Build** to the internal testers takes about 15 minutes.

**Build numbers come from Xcode Cloud**, not from `project.yml`: it counts its own builds and
stamps that number on every upload (build 11 was the first, on 2026-12-21). `CURRENT_PROJECT_VERSION`
no longer reaches TestFlight, and an upload archived on the Mac would be refused for having a
lower number. To start a new version, raise `MARKETING_VERSION` in `project.yml`. Xcode Cloud's
Settings → Build Number can only move its counter up.

### What an Xcode Cloud build needs

It builds from a fresh clone, and the clone holds neither `Odyssey.xcodeproj` (generated) nor
`Config.xcconfig` (keys). Without `ios/ci_scripts/ci_post_clone.sh` the build stops at once with
"Project Odyssey.xcodeproj does not exist at ios/Odyssey.xcodeproj".

That script makes both files, then copies `ios/Package.resolved` into the generated project:
Xcode Cloud only fetches the package versions that file pins, and without it the build stops
with "a resolved file is required when automatic dependency resolution is disabled". After
changing a package in `project.yml` (the Google Maps SDK), refresh the file: `xcodegen generate`,
let Xcode resolve the packages, then copy
`Odyssey.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved` over
`ios/Package.resolved`.

The script takes the keys from the workflow's environment variables (the workflow →
Environment → Environment Variables), each marked **Secret**:

| Name | Value |
| --- | --- |
| `DEVELOPMENT_TEAM` | the team ID, as in `ios/Config.xcconfig` |
| `GMS_API_KEY` | the Google Maps SDK for iOS key |
| `GOOGLE_CLIENT_ID` | the iOS OAuth client ID |
| `GOOGLE_REVERSED_CLIENT_ID` | the same ID reversed, as in `ios/Config.xcconfig` |
| `ODYSSEY_API_HOST` | optional; defaults to `odyssey-planner-api.fly.dev` |

If one is missing, the build stops and names it. That beats sending testers a build with a blank
map and no sign-in.

### Archiving on the Mac (only if Xcode Cloud is down)

```sh
cd ios
xcodegen generate
# Archive against a real device SDK, not the simulator:
xcodebuild -project Odyssey.xcodeproj -scheme Odyssey -configuration Release \
  -destination 'generic/platform=iOS' -archivePath build/Odyssey.xcarchive archive
```

Then Xcode → Window → Organizer → Distribute App → App Store Connect. First raise
`CURRENT_PROJECT_VERSION` in `project.yml` above Xcode Cloud's latest build number, or the upload
is refused, and check `ios/Config.xcconfig` holds production values: `API_BASE_URL` pointing at
`https://odyssey-planner-api.fly.dev`, the Google client ids, the Maps key, and
`DEVELOPMENT_TEAM`.

## 9. TestFlight first

Xcode Cloud hands every build to both groups. Internal testers (you and Roman) get it without
review, within minutes. Use it to check the things a simulator cannot: a real GPS fix moving,
the share sheet, the sign-in sheet, and whether the pins keep up while walking.

External testing (anyone else) needs a beta review, usually a day for the first build of a
version; later builds of the same version often clear faster. The beta description in TestFlight
→ Test Information is what testers read: keep it in step with the app (three steps; a day is sent as
a link that opens the app, or saved as a PDF).

## 10. Submit

Expect 24–48 hours. Common rejections for an app like this:

- Missing Sign in with Apple (§ 4 A)
- No in-app account deletion (§ 4 B): the reviewer has to find it, hence the line in § 7
- Location permission string that does not say *why* — ours does, and it is in
  `Odyssey/Resources/Info.plist`
- A reviewer unable to exercise the main feature — hence §7

---

## What is still code

Nothing known. Sign in with Apple, deleting the account and the privacy manifest are in the app.
Everything else on this page is account setup, metadata and paperwork.
