# Odyssey — web

Nuxt 4 SPA (Vue 3, TypeScript, Pinia). Implements designs 2a (desktop) and 2b (mobile, below 768px)
from `../design`, against `../docs/api-contract.md`.

## Run

```sh
nvm use            # Node 26 (root .nvmrc)
npm install
cp .env.example .env
npm run dev        # http://localhost:3000 — expects the API on :8080
```

Or the whole stack from the repo root: `docker compose up --build`.

## Environment

All three are read at **runtime** (container start), not baked into the build.

| Variable | Default | |
|---|---|---|
| `NUXT_PUBLIC_API_BASE` | `http://localhost:8080` | API address as seen from the browser |
| `NUXT_PUBLIC_GOOGLE_MAPS_KEY` | empty | Browser key, Maps JavaScript API, referrer-restricted |
| `NUXT_PUBLIC_GOOGLE_MAPS_MAP_ID` | empty | Optional cloud-styled dark map; without it the Nocturne JSON style applies |

With no Maps key the app falls back to the mockup's CSS map. It pans, zooms and re-centres like the
live one and projects pins from their real coordinates, so the full flow works offline with the
API's mock providers.

## Test

```sh
npm test           # Vitest + @vue/test-utils (happy-dom)
npm run typecheck  # app (nuxt typecheck) + tests (vue-tsc)
npm run build
```

In Docker: `docker compose --profile test run --rm web-test`.

## Layout

- `app/lib/planner.ts` — the screen's state machine (gate → locating → idle → thinking → results),
  framework-free and fully unit-tested. `app/stores/planner.ts` only wires it to the browser.
- `app/lib/groupTrip.ts` — the same for group trips; `app/stores/trip.ts` wires it and stops
  sharing while the page is hidden.
- `app/lib/apiClient.ts` — contract client; session token in memory only, one retry when a 401 says
  the session is dead. The page has one client: take it from `browserApi()` in
  `app/lib/browserDeps.ts`, a second one means a second session.
- `app/lib/radar.ts` — the radar *is* the search area: metres ↔ pixels, knob snapping, moving the
  centre, unit systems. Desktop drags it (resize knob, centre handle); mobile uses the slider only.
- `app/lib/mapCamera.ts` — pan / zoom / re-centre / panel-padding logic shared by both maps.
- `app/components/MapCanvas.vue` — one interface over `GoogleMap.vue` and `PlaceholderMap.vue`.
- `app/utils/hours.ts` — status re-derivation when the time setter moves (no round-trip).
- `app/assets/css/odyssey.css` — Nocturne rules lifted from the mockup, plus the additions the
  mockups did not draw: time setter, radius control, map controls, toast.

Planning without signing in stores nothing about the user: `odyssey.prefs` in `localStorage` holds
display preferences (radius and units, travel mode, clock, temperature). Signing in and group trips
add the sign-in token (`odyssey.auth`), one pass per trip (`odyssey.trip.*`) and the last trip that
was left (`odyssey.left-trip`); signing out removes all three.
