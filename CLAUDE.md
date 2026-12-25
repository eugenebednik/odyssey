# Odyssey — working notes

Monorepo: `api/` (Laravel 13 + Pest), `web/` (Nuxt 4 + Vitest), `ios/` (SwiftUI + OdysseyKit
package), `android/` (Kotlin + Compose; `:core` is OdysseyKit's twin). `docs/api-contract.md` is the
source of truth — change it before any of the clients. A change to OdysseyKit or `android/core`
is a change to both: same models, same state machines, same test cases.

## Rules that are easy to break

- **Anonymous planning stores nothing on our side.** The website keeps the day in the visitor's own
  browser (`localStorage`, `odyssey.day`), the apps in a private file on the phone that is left out
  of backups: picks, the plan and where it starts (decided 2026-12-23, so a reload or closing the
  app does not lose it). It never holds search words or result lists, is forgotten the day
  after the date it is for, and signing out clears it. The privacy text says all of this: change
  them together. Searching and planning without signing in still touch
  no database: cache keys stay hashes of normalised requests — never IPs, tokens or raw prompts.
  An arch test keeps `App\Models` out of the search and plan path.
- **What the database may hold** (group trips, added 2026-09-25): accounts, trips, the *latest*
  position of each trip member (erased the moment the trip is over), a trip's last day with its zone and
  the moment that ends, the one day plan a trip is sharing (with its date, zone and
  the time it sets off, never the place), day plans kept in an account before December 2026 (no
  new ones: `POST /v1/plans/saved` answers 410), and day plans someone shared as a link (added 2026-12-20: no account needed, 30 days,
  and never the sharer's starting point or route; `SharedPlanService::clean` keeps it that way).
  For somebody who should not be in a trip (added 2026-12-24): who reported whom and why, from a fixed list, who
  blocked whom, and which accounts the organizer removed; never free text, never a time, and the reporter is
  shown to nobody. Nothing else. The position
  columns are overwritten, never appended to — there is no movement history anywhere, and the
  privacy policy promises exactly that, so adding one is a product decision, not a migration.
  `tests/Arch/ArchitectureTest.php` names every class allowed to reach the database.
- **Still no cookies and no server-side session.** Sessions are stateless signed tokens. A trip
  pass (`X-Trip-Token`) is a second token type, told apart by its `typ` claim — without that
  check either would be accepted in the other's place.
- **Sign-in is Apple and Google only**, and in the Android app Google only (decided 2026-12-23: no
  Sign in with Apple there at all; the website, on every device, and the iPhone app keep both).
  There is no password column and there should never be one. Identity tokens are verified against the provider's JWKS before anything in them is
  believed; `MockIdentity` stands in locally and is refused in production.
- **Coordinates go in POST bodies**, never URLs, and are never logged. A failed query is logged
  without its message, which would repeat the row (`bootstrap/app.php`).
- **LLM output is untrusted**: go through `SearchPlan::fromUntrusted` / `Curation::fromUntrusted`.
  Facts (coordinates, hours, ratings) come from Google Places only.
- **Opening status is never cached** — `VenueSearchService::present()` recomputes it per request.
- LLM providers (`claude` default, `openai`, `gemini`) extend `StructuredLlm` and share `Prompts`;
  add a provider there, never in a controller or service.
- Day plans: the LLM advises (dwell, notes, proposed order) but `RouteOptimizer` decides the
  order; never let model output set geometry or times directly. The PDF is rendered from
  validated, escaped client data with remote fetching disabled.
- Only `App\Integrations` may make HTTP calls; controllers never touch providers directly.
- **The API runs under Octane, so nothing may outlive a request by accident.** A worker boots
  the application once and answers hundreds of requests with it. A value kept in a static
  property, a `static` variable, `once()`, or on a service that is built before the first
  request is still there for the next visitor: code that was safe under php-fpm can now show
  one request's data in another. Keep per-request values on objects the container builds
  during the request, or in the cache store. The only long-lived service of ours is
  `OutboundConnections` (the kept HTTPS connections; it holds no headers, tokens or cookies).
  `tests/Feature/OctaneStateTest.php` fails on the common ways to break this. It does not
  prove a change safe: review anything that adds a singleton, resolves a service in a
  provider's `boot()`, or touches the `warm` list in `config/octane.php`. A change made by
  hand on the machine (config, cache) shows only after a restart.
- Google Geocoding/Weather put the key in the URL: never include URLs or chained HTTP
  exceptions in `UpstreamException` messages.
- Design is Nocturne (see `design/README.md`): accent as lines/glow, never large fills. The time
  setter and radius control are additions that must keep matching it.

## Commands

- API tests: `cd api && ./vendor/bin/pest` · style: `./vendor/bin/pint`
- The suite runs on in-memory SQLite while production is Postgres, so keep schema and queries
  portable — no Postgres-only SQL, or the tests stop describing production.
- Web: `cd web && npm test && npm run typecheck` (Node 26, see `.nvmrc`)
- iOS logic: `./ios/scripts/test.sh` (app target needs full Xcode + `xcodegen`)
- Android: `cd android && ./gradlew :core:test :app:testDebugUnitTest :app:lintDebug` (JDK 21; see `android/README.md`)
- Whole stack: `docker compose up --build` (mock providers unless keys are in root `.env`)
- Local PHP prints a harmless `redis.so` startup warning; the app uses predis.
- Commits follow Conventional Commits — the release workflow derives the version from them.
