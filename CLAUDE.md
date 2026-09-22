# Odyssey — working notes

Monorepo: `api/` (Laravel 13 + Pest), `web/` (Nuxt 4 + Vitest), `ios/` (SwiftUI + OdysseyKit
package). `docs/api-contract.md` is the source of truth — change it before any of the three.

## Rules that are easy to break

- **No user data.** No database, models, sessions or cookies (an arch test enforces it). Cache
  keys must stay hashes of normalised requests — never IPs, tokens or raw prompts.
- **Coordinates go in POST bodies**, never URLs, and are never logged.
- **LLM output is untrusted**: go through `SearchPlan::fromUntrusted` / `Curation::fromUntrusted`.
  Facts (coordinates, hours, ratings) come from Google Places only.
- **Opening status is never cached** — `VenueSearchService::present()` recomputes it per request.
- LLM providers (`claude` default, `openai`, `gemini`) extend `StructuredLlm` and share `Prompts`;
  add a provider there, never in a controller or service.
- Day plans: the LLM advises (dwell, notes, proposed order) but `RouteOptimizer` decides the
  order; never let model output set geometry or times directly. The PDF is rendered from
  validated, escaped client data with remote fetching disabled.
- Only `App\Integrations` may make HTTP calls; controllers never touch providers directly.
- Google Geocoding/Weather put the key in the URL: never include URLs or chained HTTP
  exceptions in `UpstreamException` messages.
- Design is Nocturne (see `design/README.md`): accent as lines/glow, never large fills. The time
  setter and radius control are additions that must keep matching it.

## Commands

- API tests: `cd api && ./vendor/bin/pest` · style: `./vendor/bin/pint`
- Web: `cd web && npm test && npm run typecheck` (Node 24, see `.nvmrc`)
- iOS logic: `./ios/scripts/test.sh` (app target needs full Xcode + `xcodegen`)
- Whole stack: `docker compose up --build` (mock providers unless keys are in root `.env`)
- Local PHP prints a harmless `redis.so` startup warning; the app uses predis.
- Commits follow Conventional Commits — the release workflow derives the version from them.
