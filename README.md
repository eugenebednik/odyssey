# Odyssey

A travel companion. It finds where you are, asks what you feel like doing — *"I want to bike
today"*, *"museums"*, *"I'm here and hungry"* — and shows what is actually open around you, at
the time you choose, on a live Google Map.

- **Location** comes from the device; if unavailable (or wrong — VPNs!) you set it by hand. It
  can be changed at any time from the pill at the top of the map.
- **Time** defaults to the device clock and is just as changeable: plan for tonight or tomorrow.
- **Radius** is the radar on the map: resize it (drag on desktop, slider everywhere), from a few
  hundred metres up to 100 mi / 160 km.
- **Units** (metric / imperial), **temperature** (°C / °F), **clock** (12-hour / 24-hour) and
  **travel mode** (walking / driving times via Google Routes) are each their own setting, one tap
  away on the main screen.
- **Plan my day**: tick two to eight results and get the best round trip through them — out,
  around and back without doubling back, scheduled around opening hours, drawn on the map and
  exportable as a styled PDF that prints each stop's address and a Google Maps link. The LLM
  judges how long each stop deserves and writes the notes; an exact optimiser working from real
  Google travel times has the last word on the order.
- Each venue carries its **address**, what it is **known for**, and up to three specific things
  **worth trying** — dishes, drinks, exhibits. Those suggestions are verified server-side against
  that venue's own reviews before they are shown, and labelled with where they came from, so the
  list is trustworthy (and often empty) rather than invented.
- An **LLM** (Claude Sonnet by default; GPT-5.5 or Gemini optional) interprets the request and
  writes the copy; **Google Places** supplies the facts — coordinates, opening hours, ratings —
  so the venues are real.
- **No user data is stored.** No accounts, no database, no cookies. Sessions are anonymous,
  stateless tokens; the cache holds hashed, expiring query results only.

```
┌────────────┐   ┌────────────┐        ┌──────────────────────────────┐
│ web (Nuxt) │   │ iOS (Swift)│        │ Claude / OpenAI / Gemini     │
└─────┬──────┘   └─────┬──────┘   ┌───▶│ Google Places · Geocoding    │
      └───────┬────────┘          │    │ Google Routes · Weather      │
              ▼                   │    └──────────────────────────────┘
      ┌──────────────┐    ┌───────┴───────┐    ┌───────┐
      │ Nginx :8080  │───▶│ Laravel (FPM) │───▶│ Redis │  15-min response cache
      └──────────────┘    └───────────────┘    └───────┘  + rate limiting
```

| Path | What |
|---|---|
| `api/` | Laravel 13 API (PHP 8.6, Pest). Stateless; providers behind interfaces with mocks. |
| `web/` | Nuxt 4 single-page app (Vue 3, TypeScript, Vitest). Desktop + mobile web. |
| `ios/` | SwiftUI iPhone app + `OdysseyKit` Swift package (logic and tests). |
| `docs/api-contract.md` | The API contract all three implement. **Change it first.** |
| `design/` | Design handoff (Nocturne, approved options 2a/2b). |
| `.github/workflows/` | CI on PRs; tag → release → images → deploy on merge to `main`. |

## Run it

Requires Docker. No keys needed — without them the stack serves realistic mock data.

```sh
docker compose up --build
```

- Web app → http://localhost:3000
- API → http://localhost:8080 (`/healthz`)

Mock mode knows a handful of cities for manual location entry (Lisbon, Porto, Barcelona,
London, Paris, Berlin, Rome, Amsterdam, New York, San Francisco, Tokyo) and places four sample
venues per intent around wherever you are.

## Go live (real venues, real map)

Copy `.env.example` to `.env` in the repo root, fill in keys, and `docker compose up -d`.
Each service switches from mock to live as soon as its key is present. **Click-by-click
instructions, including the optional service account: [`docs/google-setup.md`](docs/google-setup.md).**
- [`docs/sign-in-setup.md`](docs/sign-in-setup.md) — Sign in with Apple and Google (only needed for group trips and saved plans)

1. **Google Cloud project** — create one at console.cloud.google.com and attach billing.
2. **Enable APIs** (APIs & Services → Library): *Places API (New)*, *Geocoding API*,
   *Routes API*, *Weather API*, *Maps JavaScript API* (+ *Maps SDK for iOS* for the iPhone app).
3. **Server key** → `GOOGLE_MAPS_API_KEY`. Restrict it to Places (New), Geocoding, Routes and
   Weather.
   It never leaves the API container.
4. **Browser key** → `GOOGLE_MAPS_BROWSER_KEY`. Restrict it to *Maps JavaScript API* and to
   the HTTP referrer `http://localhost:3000/*` (add your real domain later). This key is
   public by nature — the restrictions are what protect it.
5. *(Optional)* **Map ID** → `GOOGLE_MAPS_MAP_ID` for a cloud-styled dark map.
6. **LLM key** — Claude is the default: console.anthropic.com → API keys →
   `ANTHROPIC_API_KEY` (`claude-sonnet-5`, effort `medium`). Alternatives:
   `LLM_PROVIDER=openai` + `OPENAI_API_KEY` (`gpt-5.5`, reasoning `medium`), or
   `LLM_PROVIDER=gemini` + `GEMINI_API_KEY`.
7. **iOS key** → a third key restricted to *Maps SDK for iOS* and your bundle id, in
   `ios/Config.xcconfig` (see `ios/README.md`).

Set a budget alert in Google Cloud and a spend limit with your LLM provider before sharing the app.

## Configuration

Everything is an environment variable; the full annotated list is in `api/.env.example`.

| Setting | Default | |
|---|---|---|
| `LLM_PROVIDER` | `claude` | `claude` · `openai` · `gemini` — which model plans and curates |
| `ANTHROPIC_MODEL` / `ANTHROPIC_EFFORT` | `claude-sonnet-5` / `medium` | Claude settings |
| `OPENAI_MODEL` / `OPENAI_REASONING_EFFORT` | `gpt-5.5` / `medium` | OpenAI settings |
| `ODYSSEY_PROVIDER_MODE` | `auto` | `auto` · `live` (fail without keys) · `mock` |
| `ODYSSEY_CACHE_TTL_SEARCH` | `900` | seconds identical searches are served from Redis |
| `ODYSSEY_CACHE_COORD_PRECISION` / `ODYSSEY_CACHE_TIME_BUCKET` | `3` / `15` | what counts as "identical": ≈110 m, 15-min slot |
| `ODYSSEY_CACHE_ENABLED` | `true` | master switch |
| `ODYSSEY_RATE_LIMIT_GLOBAL` / `_SEARCH` / `_SESSION` | `120` / `12` / `10` | per IP per minute |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:3000` | browser origins allowed to call the API |
| `TRUSTED_PROXIES` | *(none)* | proxy CIDRs whose `X-Forwarded-For` is trusted |

Cached searches never go stale on "open now": opening status and distance are recomputed on
every request; only the expensive LLM + Places work is cached. For a hosted Redis (e.g.
ElastiCache) set `REDIS_HOST`, or `REDIS_URL=tls://…:6379` with in-transit encryption.

## Tests

```sh
docker compose --profile test run --rm api-test   # API  · Pest
docker compose --profile test run --rm web-test   # Web  · Vitest
./ios/scripts/test.sh                              # iOS  · Swift Testing (macOS)
```

Without Docker: `cd api && composer install && cp .env.example .env && php artisan key:generate
&& ./vendor/bin/pest`, and `cd web && npm ci && npm test`.

## Security model

- HTTPS terminates in front of Nginx; HSTS is sent on secure requests.
- Every `/v1` endpoint except `POST /v1/session` needs a short-lived signed token (HS256 JWT,
  1 h). Tokens are anonymous and never stored.
- Strict input validation, 16 KB body limit, JSON only, per-IP rate limits, CORS allow-list,
  hardened response headers, no stack traces or upstream details in errors.
- Coordinates only travel in POST bodies, never in URLs, and are not logged.
- LLM output is treated as untrusted: it can only pick from venues Google returned, text is
  length-capped, and user text is fenced off from instructions.
- Production refuses to boot with mock providers or missing keys. Containers run unprivileged.

## Releasing

Pull requests run the full CI (API, web, iOS, Docker boot). Merging to `main` re-runs CI, bumps
the version from Conventional Commit prefixes (`fix:` patch · `feat:` minor · `feat!:` major),
tags it, creates a GitHub release and publishes `api`, `nginx` and `web` images to GHCR. The
deploy job is wired but dormant until hosting exists — set the repository variable
`DEPLOY_ENABLED=true` and fill in the roll-out step in `.github/workflows/deploy.yml`.
