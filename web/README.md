# Odyssey — web

Nuxt 4 (Vue 3, TypeScript, Pinia), against `../docs/api-contract.md`. Three steps, one at a time: say it, pick
places, your day. A sheet over a map on a phone, a column beside it from 700 px.

## Run

```sh
nvm use            # Node 26 (root .nvmrc)
npm install
cp .env.example .env
npm run dev        # http://localhost:3000 — expects the API on :8080
```

Or the whole stack from the repo root: `docker compose up --build`.

## Environment

All of them are read at **runtime** (container start), not baked into the build.

| Variable | Default | |
|---|---|---|
| `NUXT_PUBLIC_API_BASE` | `http://localhost:8080` | API address as seen from the browser |
| `NUXT_PUBLIC_GOOGLE_MAPS_KEY` | empty | Browser key, Maps JavaScript API, referrer-restricted |
| `NUXT_PUBLIC_GOOGLE_MAPS_MAP_ID` | empty | Optional cloud-styled dark map; without it the Nocturne JSON style applies |
| `NUXT_PUBLIC_GOOGLE_CLIENT_ID` | empty | Web OAuth client. Without it the button is there and says that signing in is not set up |
| `NUXT_PUBLIC_APPLE_SERVICES_ID` | empty | Services ID for Sign in with Apple; the same without it |

With no Maps key there is a map without tiles (`PlaceholderMap.vue`). It pans, zooms and frames like the live
one and draws the same places, so everything works offline with the API's mock providers.

## Test

```sh
npm test           # Vitest + @vue/test-utils (happy-dom)
npm run typecheck  # app (nuxt typecheck) + tests (vue-tsc)
npm run build
npm run test:built # the built server: nothing of one visitor in the page of another (needs a build)
```

In Docker: `docker compose --profile test run --rm web-test`.

## The first screen comes from the server

`/`, `/t/…` and the texts are rendered by Nitro, `/p/…` and `/auth/…` in the browser. The server's page is the
same for everybody. Three things follow from that:

- **One Node process answers many people.** Stores start in `onMounted`, never on the server, and nothing that
  can change may stand outside of a component or store. `tests/unit/server.test.ts` lists the few exceptions
  with their reasons and fails on a new one.
- **It is on screen before its code is.** `app/lib/early.ts` is a small script in the head: it remembers what is
  pressed until the app can hear it, covers the question while a kept day is on its way, and says so when the
  code does not come. `takeOver()` ends it.
- **What the first question does not need is fetched later**: `lazy()` in `app/lib/lazy.ts`. A static import in
  `PlannerScreen.vue` or `AppFrame.vue` is paid for by every first visit. The map is asked for once a place is
  known.

The font is our own copy of Inter (`app/assets/fonts`, SIL OFL), Latin and Latin Extended. Until it is there a
font of the device stands in, scaled to the same width (`odyssey.css`).

## Layout

- `app/lib/planner.ts`: the state machine of the three steps, framework-free and fully unit-tested; the twin of
  the ones in OdysseyKit and `android/core`. `app/stores/planner.ts` only wires it to the browser.
- `app/lib/groupTrip.ts`: the same for group trips, wired by `app/stores/trip.ts`.
- `app/lib/trail.ts`: the Back button. An entry holds names and small numbers, never words or places.
- `app/lib/dayStore.ts`: the day this browser keeps, and everything it checks before it believes it.
- `app/lib/apiClient.ts`: contract client; session token in memory only, one retry when a 401 says the session
  is dead. The page has one client: take it from `browserApi()` in `app/lib/browserDeps.ts`, a second one means
  a second session.
- `app/lib/mapScene.ts` and `tripScene.ts`: what is on the map, for both maps. `app/lib/mapCamera.ts`: pan, zoom
  and the part of the map that no panel covers.
- `app/components/AppFrame.vue`: bar, panel, sheets and map, and where the focus goes. `PlannerScreen.vue`,
  `TripScreen.vue` and `PlanLinkView.vue` fill it.
- `app/components/MapCanvas.vue`: one interface over `GoogleMap.vue` and `PlaceholderMap.vue`.
- `app/assets/css/odyssey.css`: Nocturne, and what more than one component uses.

## What the browser keeps

No cookies of ours, and nothing on the server for planning without an account. In `localStorage`:

| Key | |
|---|---|
| `odyssey.day` | What was picked and planned: until the day after it, 30 days at most, or until "Clear my day" |
| `odyssey.prefs` | How far and by what, units, clock, temperature |
| `odyssey.legal` | The texts of Privacy, Cookies and Terms, to read without a signal |
| `odyssey.auth` | The sign-in token |
| `odyssey.trip.*`, `odyssey.open-trip`, `odyssey.left-trip` | One pass per group trip until it is over, the trip opened last, and the last trip that was left |

Signing out removes everything but `odyssey.prefs` and `odyssey.legal`.
