# Odyssey

A travel companion that plans a day out in three steps, on a live Google Map.

1. **Say it.** Tell it in your own words what you feel like doing: *"I want to bike today"*,
   *"museums"*, *"I'm here and hungry"*. Where you are comes from the device, or you type a place.
2. **Pick places.** It shows what is actually open around you at the time you choose, and you add the
   ones you like. When, how far (up to an hour on foot or by car) and where from are each one tap
   away.
3. **Your day.** One loop out from where you start and back, in an order that keeps the way short and
   gets you to each place while it is open. Make a stay longer, move a stop or take one out by hand.
   Open directions to the next stop, save the day as a PDF, or send it as a link.

- **Group trips**: start one with a day, send the link, and whoever joins can put themselves on the
  map for the others. Starting one is the only thing that needs an account (Apple or Google; in the
  Android app Google). Joining needs a name.
- The LLM judges how long each stop deserves and writes the notes; an exact optimiser working from real
  Google travel times has the last word on the order.
- Each venue carries its **address**, what it is **known for**, and up to three specific things
  **worth trying** — dishes, drinks, exhibits. Those suggestions are verified server-side against
  that venue's own reviews before they are shown, and labelled with where they came from, so the
  list is trustworthy (and often empty) rather than invented.
- An **LLM** (Claude Sonnet by default; GPT-5.5 or Gemini optional) interprets the request and
  writes the copy; **Google Places** supplies the facts — coordinates, opening hours, ratings —
  so the venues are real.
- **Planning stores nothing on our side.** Sessions are anonymous, stateless tokens; the cache holds
  hashed, expiring query results only. The day you made stays in your own browser, or on your own
  phone, until the day after it. The database holds accounts, group trips until 30 days after their last
  day, each member's *latest* position (never a history) until shortly after the others stop seeing it, and
  days sent as a link for 30 days. No cookies of ours.

```
┌────────────┐ ┌────────────┐ ┌────────────┐  ┌──────────────────────────────┐
│ web (Nuxt) │ │ iOS (Swift)│ │  Android   │  │ Claude / OpenAI / Gemini     │
└─────┬──────┘ └─────┬──────┘ └─────┬──────┘  │ Google Places · Geocoding    │
      └──────────────┼──────────────┘    ┌───▶│ Google Routes · Weather      │
                     ▼                   │    └──────────────────────────────┘
      ┌──────────────────────────────────┴┐    ┌──────────┐
      │ Laravel Octane (FrankenPHP) :8080 │─┬─▶│ Redis    │  15-min response cache + rate limiting
      └───────────────────────────────────┘ │  └──────────┘
                                            │  ┌──────────┐
                                            └─▶│ Postgres │  accounts, group trips, days sent as a link
                                               └──────────┘
```

| Path | What |
|---|---|
| `api/` | Laravel 13 API (PHP 8.6, Octane on FrankenPHP, Pest). Providers behind interfaces with mocks. |
| `web/` | Nuxt 4 single-page app (Vue 3, TypeScript, Vitest). Desktop + mobile web. |
| `ios/` | SwiftUI iPhone app + `OdysseyKit` Swift package (logic and tests). |
| `android/` | Kotlin + Compose Android app; its `:core` is OdysseyKit's twin. |
| `docs/api-contract.md` | The API contract all of them implement. **Change it first.** |
| `design/` | Design handoff (Nocturne), and the three-step redesign in `2026-12-three-steps/`. |
| `.github/workflows/` | CI on PRs; tag → release → images → deploy on merge to `main`; an hourly request that wakes the API to clean up. |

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
- [`docs/sign-in-setup.md`](docs/sign-in-setup.md) — Sign in with Apple and Google (only needed to start group trips)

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
   `ANTHROPIC_API_KEY` (`claude-sonnet-5-6`, effort `medium`). Alternatives:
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
| `ANTHROPIC_MODEL` / `ANTHROPIC_EFFORT` | `claude-sonnet-5-6` / `medium` | Claude settings |
| `OPENAI_MODEL` / `OPENAI_REASONING_EFFORT` | `gpt-5.5` / `medium` | OpenAI settings |
| `ODYSSEY_PROVIDER_MODE` | `auto` | `auto` · `live` (fail without keys) · `mock` |
| `ODYSSEY_CACHE_TTL_SEARCH` | `900` | seconds identical searches are served from Redis |
| `ODYSSEY_CACHE_COORD_PRECISION` / `ODYSSEY_CACHE_TIME_BUCKET` | `3` / `15` | what counts as "identical": ≈110 m, 15-min slot |
| `ODYSSEY_CACHE_ENABLED` | `true` | master switch |
| `ODYSSEY_RATE_LIMIT_GLOBAL` / `_SEARCH` / `_PLAN_EDIT` / `_SESSION` | `120` / `12` / `40` / `30` | per IP per minute |
| `ODYSSEY_RATE_LIMIT_TRIP_MEMBER` / `_TRIP_IP` | `60` / `900` | group trips, per member and per IP per minute |
| `ODYSSEY_RATE_LIMIT_TRIP_ROUTE_MEMBER` / `_TRIP_ROUTE_IP` | `30` / `120` | the way to the group, which Google charges for |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:3000` | browser origins allowed to call the API |
| `TRUSTED_PROXIES` | *(none)* | proxy CIDRs whose `X-Forwarded-For` is trusted |
| `OCTANE_WORKERS` | `8` | requests the API can have in flight; each worker holds the booted application |
| `ODYSSEY_CONNECTION_MAX_IDLE` | `30` | seconds without a request after which a worker closes its kept connections |

Cached searches never go stale on "open now": opening status and distance are recomputed on
every request; only the expensive LLM + Places work is cached. For a hosted Redis (e.g.
ElastiCache) set `REDIS_HOST`, or `REDIS_URL=tls://…:6379` with in-transit encryption.

## Performance

The API runs on [Laravel Octane](https://laravel.com/docs/octane) with
[FrankenPHP](https://frankenphp.dev) in worker mode. One process answers HTTP itself and keeps
the application booted in 8 workers, where Nginx and php-fpm used to load the framework again
for every request.

- **The application stays loaded.** CPU time one request costs, measured on PHP 8.5 on the
  image under the limits of its Fly machine (1 shared CPU, 512 MB, mock providers, 8 requests
  at once):

  | Request | php-fpm | Octane |
  |---|---|---|
  | `GET /healthz` | 2.1 ms | 0.9 ms |
  | `GET /v1/legal` | 6.3 ms | 1.3 ms |
  | `POST /v1/session` | 2.6 ms | 1.4 ms |
  | `POST /v1/context` | 2.7 ms | 1.4 ms |
  | `POST /v1/venues/search` | 3.1 ms | 2.6 ms |

- **Connections are kept.** A worker keeps its Postgres connection and its HTTPS connections
  to Google and to the model provider from one request to the next. Laravel's HTTP client on
  its own opens a new connection, with a new TLS handshake, for every call, so every outbound
  call goes through one kept handler instead (`api/app/Integrations/Http`). Counted by a test
  server standing in for the model provider: 10 searches made 20 calls on 2 connections, where
  the php-fpm image opened 20; 24 more searches, 8 at a time, made 48 calls on 6 more
  connections, where it opened 48.
- **Idle connections are closed, not trusted.** The Fly machine is suspended when nobody calls
  it, and a connection that sat through a suspension is dead at the other end. A worker that
  has had no request for 30 seconds (`ODYSSEY_CONNECTION_MAX_IDLE`) closes its connections
  before it handles the next one. Health checks do not count as requests.
- **Work is not repeated.** Identical searches are answered from the cache for 15 minutes.
  Google's access token is cached for as long as it is valid, and the sign-in providers'
  signing keys for 24 hours.
- **Answers are compressed** with zstd, Brotli or gzip, whichever the client takes.

What this costs is memory: on PHP 8.6 the 8 workers hold 175 to 195 MB where Nginx and the
php-fpm pool held 55 to 75 MB. What it does not change is the number of calls to Google and to the model: keeping a
connection saves the handshake around a call, and only the cache saves the call itself.

## Tests

```sh
docker compose --profile test run --rm api-test   # API  · Pest
docker compose --profile test run --rm web-test   # Web  · Vitest
./ios/scripts/test.sh                              # iOS  · Swift Testing (macOS)
```

Without Docker: `cd api && composer install && cp .env.example .env && php artisan key:generate
&& ./vendor/bin/pest`, and `cd web && npm ci && npm test`.

## Security model

- HTTPS terminates in front of the API; HSTS is sent on secure requests.
- Every `/v1` endpoint except `POST /v1/session` and `GET /v1/legal` needs a short-lived signed token (HS256 JWT,
  1 h). Tokens are anonymous and never stored.
- Strict input validation, 32 KB body limit, JSON only, per-IP rate limits, CORS allow-list,
  hardened response headers, no stack traces or upstream details in errors.
- Coordinates only travel in POST bodies, never in URLs, and are not logged.
- LLM output is treated as untrusted: it can only pick from venues Google returned, text is
  length-capped, and user text is fenced off from instructions.
- Production refuses to boot with mock providers or missing keys. Containers run unprivileged.

## Releasing

Pull requests run the full CI (API, web, iOS, Docker boot). Merging to `main` re-runs CI, bumps
the version from Conventional Commit prefixes (`fix:` patch · `feat:` minor · `feat!:` major),
tags it, creates a GitHub release and publishes `api` and `web` images to GHCR. With the
repository variable `DEPLOY_ENABLED=true` the same run then deploys those two images to Fly.io
(`.github/workflows/deploy.yml`): the API first, then the web app, each with its own deploy
token, and it ends by asking both live apps for an answer. The Deploy workflow can also be run
by hand with any released version, which is how a roll-back is done.

`main` is protected: a change reaches it only through a pull request with all four checks green.
