# Signing in: Apple and Google

Odyssey has no passwords. People sign in through Apple or Google, the client gets an identity
token, and the API verifies that token against the provider's published signing keys before
believing a word of it. Nothing else is stored about the account beyond the provider's id for
the person, their name, and their email address where the provider gives us one.

**None of this is needed to develop.** With no client ids configured the API uses a mock
verifier that accepts `mock:<subject>:<email>:<name>`, so the whole flow works locally. The mock
is refused in production, because a verifier that believes whatever it is told is an open door
to every account.

Signing in is only needed to **start a group trip**. Searching, planning, exporting a PDF and sending
a day as a link work signed out, and so does joining a trip.

**Who offers what:** the website (on every device) and the iPhone app offer Apple and Google, the
Android app only Google. Apple and Google make two separate accounts, so somebody who signed up with
Apple finds their trips on the website, not in the Android app.

## What you need to create

| Provider | What | Goes in |
|---|---|---|
| Apple | App ID (the iPhone app's bundle id) | `APPLE_CLIENT_IDS` |
| Apple | Services ID (for the web app) | `APPLE_CLIENT_IDS` (comma-separated) |
| Google | OAuth client — iOS | `GOOGLE_OAUTH_CLIENT_IDS` |
| Google | OAuth client — Web | `GOOGLE_OAUTH_CLIENT_IDS` (comma-separated) |
| Google | OAuth client — Android | nowhere: Google only wants to know the app (`docs/play-store.md` § 4) |

These are **audiences**, not secrets: they say which apps' tokens we accept. A genuine Apple
token minted for somebody else's app is still not ours to trust, which is what checking them
prevents. There is no client secret anywhere in Odyssey, because we never exchange an
authorization code — the client hands us an identity token and we verify its signature.

## 1. Apple

Sign in with Apple is **required on iOS** once you offer any other third-party sign-in, so
including it keeps App Store review clean.

1. <https://developer.apple.com/account/resources/identifiers/list>
2. Your App ID (`com.eugenebednik.odyssey`) → enable **Sign in with Apple** → Save.
3. **+** → **Services IDs** → describe it, e.g. `com.eugenebednik.odyssey.web`.
   - Enable **Sign in with Apple** → **Configure**:
     - Primary App ID: the App ID above.
     - Domains: `odyssey.eugenebednik.com` and `odyssey-web.fly.dev`
     - Return URLs: `https://odyssey.eugenebednik.com/` and `https://odyssey-web.fly.dev/` (Apple
       rejects bare domains here.)
4. The Odyssey target already asks for the capability (`ios/Odyssey/Resources/Odyssey.entitlements`).
   Automatic signing turns it on for the App ID the first time a build needs it, so step 2 is
   only a check.

```
APPLE_CLIENT_IDS=com.eugenebednik.odyssey,com.eugenebednik.odyssey.web
```

The iPhone app sends the bundle id as its audience; the web app sends the Services ID. Both must
be listed or one of the two platforms will be rejected.

The iPhone uses the system's Sign in with Apple button (`ios/Odyssey/Services/AppleSignIn.swift`).
The web uses Apple's own popup through `appleid.auth.js` (`web/app/components/AppleSignInButton.vue`),
with the Services ID from step 3 as `NUXT_PUBLIC_APPLE_SERVICES_ID` (set in `fly/web.toml`; for
Docker in the root `.env`). It exists since 23 December 2026, with the domains and return URLs above.
The button is always there. With no Services ID it says that signing in with Apple is not set up,
except in development, where it reaches the mock verifier instead. If Apple
asks you to verify a domain with a file, put it in `web/public/.well-known/` so it is served from
the site's root.

**Apple sends a name once.** On the very first authorisation, and never again. The client passes
it along as `name` and we use it only when the token itself carries none. If you wipe the
account and sign in again, Apple will not resend it — revoke the app under Settings → Apple ID →
Sign in with Apple to get a first authorisation back while testing.

**Deleting an account ends it at Apple, too.** Apple asks for that (App Store guideline 5.1.1(v)). It takes a
key, which only the owner of the developer account can make, and which is a secret:

1. developer.apple.com → Certificates, Identifiers & Profiles → Keys → **+**, name it, tick **Sign in with
   Apple**, choose the App ID `com.eugenebednik.odyssey` as the primary one, and register it.
2. Download the `.p8` file. Apple lets you do that **once**. Note the Key ID. The Team ID is in the top right.
3. Set the three on Fly, from the folder with the file:

   ```sh
   flyctl secrets set -a odyssey-planner-api APPLE_TEAM_ID=<team> APPLE_KEY_ID=<key id> \
     APPLE_PRIVATE_KEY="$(base64 < AuthKey_<key id>.p8 | tr -d '\n')"
   ```

4. Keep the file in a password manager, and nowhere else.

Without the key everything works as before: the account is deleted, and the person reads how to take Odyssey
off their list at Apple themselves. The website's Services ID has to end in `.web`: that is how the API knows
that Apple wants the return URL (`ODYSSEY_WEB_URL` with a `/`) in the exchange.

**Apple may hide the email.** People can choose a private relay address, or withhold it. That is
fine: accounts are keyed on Apple's id for the person, not on email.

The Android app has no Sign in with Apple (removed in December 2026), so no Services ID, domain or
return address is needed for it.

## 2. Google

Same Cloud project as the Maps keys.

1. <https://console.cloud.google.com/apis/credentials>
2. **Create credentials → OAuth client ID → Web application**
   - Authorised JavaScript origins: `https://odyssey.eugenebednik.com`, `https://odyssey-web.fly.dev` and
     `http://localhost:3000`
   - Authorised redirect URIs: the same three origins followed by `/auth/google` (the sign-in
     window returns there; see `web/app/components/GoogleSignInButton.vue`)
3. **Create credentials → OAuth client ID → iOS**
   - Bundle ID: `com.eugenebednik.odyssey`
4. Configure the OAuth consent screen if prompted. Scopes: `openid`, `email`, `profile` — no
   more. Odyssey does not read your Google contacts, calendar or anything else.

```
GOOGLE_OAUTH_CLIENT_IDS=<web client id>,<ios client id>
```

## 3. Tell the API

Locally, in the root `.env`:

```
APPLE_CLIENT_IDS=...
GOOGLE_OAUTH_CLIENT_IDS=...
ODYSSEY_WEB_URL=http://localhost:3000
```

On Fly:

```sh
flyctl secrets set -a odyssey-planner-api \
  APPLE_CLIENT_IDS='com.eugenebednik.odyssey,com.eugenebednik.odyssey.web' \
  GOOGLE_OAUTH_CLIENT_IDS='<web>,<ios>' \
  ODYSSEY_WEB_URL='https://odyssey.eugenebednik.com'
```

`ODYSSEY_WEB_URL` is what a trip's share link points at, so it must be the web app's public
origin — a wrong value produces links that go nowhere.

## Checking it works

A provider with no client ids is simply off, and the API says so rather than failing obscurely:

```sh
curl -sS -X POST https://odyssey-planner-api.fly.dev/v1/auth/sign-in \
  -H 'Content-Type: application/json' -H "Authorization: Bearer $SESSION" \
  -d '{"provider":"apple","idToken":"anything"}'
# not configured →  503 sign_in_unavailable
# configured, bad token →  401 identity_rejected
```

Signing keys are cached for a day, so the first sign-in after a deploy pays one round trip to
Apple or Google and the rest do not.

## Deleting an account

`DELETE /v1/me` erases the account, every trip it hosts with everyone's position inside, and the
person's name and last position in the trips they joined: those joined while signed in, and those the
client holds a pass for and sends along, which were joined before signing in. All of it happens in one step,
or none of it. The website and both apps have it in the
Menu, under Your account → Delete my account, and it is not reversible. Odyssey does not
"deactivate" accounts — there is nothing left afterwards to reactivate.
