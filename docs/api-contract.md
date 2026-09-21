# Odyssey API contract (v1)

Single source of truth for the Laravel API (`api/`), the Nuxt web app (`web/`) and the
SwiftUI iPhone app (`ios/`). Change this file first, then the three implementations.

- Base URL (local): `http://localhost:8080`
- All bodies are JSON (`Content-Type: application/json`, `Accept: application/json`).
- Every `/v1/*` endpoint except `POST /v1/session` requires `Authorization: Bearer <token>`.
- Anything carrying coordinates is a `POST` so locations never end up in URLs / access logs.
- Responses are `Cache-Control: no-store`. The API stores no user data.
- Distances are always metres; clients format km / mi.
- `localTime` is the **wall-clock time at the searched location**, `YYYY-MM-DDTHH:mm`, no
  offset. It defaults to the device clock and is user-adjustable. Opening hours are evaluated
  against it in the venue's own local time, so no timezone maths is needed on the client.

## Errors

```json
{ "error": { "code": "validation_failed", "message": "The given data was invalid.", "details": { "radius.value": ["…"] } } }
```

| HTTP | code | when |
|---|---|---|
| 400 | `bad_request` | malformed JSON |
| 401 | `unauthenticated` | missing / invalid token |
| 401 | `token_expired` | expired token — call `POST /v1/session` again and retry once |
| 404 | `not_found` | unknown route, or location search with no match (`location_not_found`) |
| 413 | `payload_too_large` | body over 16 KB |
| 422 | `validation_failed` | `details` maps field → messages |
| 429 | `rate_limited` | `Retry-After` header is set |
| 502 | `upstream_failed` | Google or the LLM provider unavailable |
| 500 | `server_error` | anything else (no internals leaked) |

## `GET /healthz`
`200 { "status": "ok" }` — no auth.

## `POST /v1/session`
Issues a short-lived anonymous token (stateless signed JWT; nothing is persisted).

Request: `{ "client": "web" | "ios" }`
Response `201`:
```json
{ "token": "eyJ…", "tokenType": "Bearer", "expiresAt": "2026-09-20T15:20:00Z" }
```

## `POST /v1/locations/search`
Manual location entry (State A — location gate).

Request: `{ "query": "Lisbon Alfama" }` (2–120 chars)
Response `200`:
```json
{ "results": [ { "label": "Alfama · Lisbon", "city": "Lisbon", "lat": 38.7118, "lng": -9.1300 } ] }
```
`city` is the town/city part of the label (nullable). Up to 5 results, best first. Empty match → `404 location_not_found`.

## `POST /v1/locations/reverse`
Names a device fix for the location pill.

Request: `{ "lat": 38.7118, "lng": -9.13 }`
Response `200`: `{ "location": { "label": "Alfama · Lisbon", "city": "Lisbon", "lat": 38.7118, "lng": -9.13 } }`
If nothing is found the label falls back to `"38.7118, -9.1300"` and `city` is `null`.

## `POST /v1/context`
Feeds the idle-state stat tiles (Weather / Daylight).

Request: `{ "location": { "lat": 38.7118, "lng": -9.13 }, "localTime": "2026-09-20T14:20" }`
Response `200`:
```json
{
  "weather": { "temperatureC": 22.0, "temperatureF": 71.6, "condition": "Clear" },
  "daylight": { "sunrise": "07:21", "sunset": "19:48", "remainingMinutes": 328 },
  "timeZone": "Europe/Lisbon"
}
```
`weather`, `daylight` and `timeZone` are each nullable — render `—` when null.

## `POST /v1/venues/search`
The main call. The LLM turns the free-text prompt into place searches, Google Places supplies
the facts (coordinates, hours, ratings), the LLM then ranks and writes the blurbs.

Request:
```json
{
  "location": { "lat": 38.7118, "lng": -9.13, "label": "Alfama · Lisbon" },
  "localTime": "2026-09-20T14:20",
  "radius": { "value": 2, "unit": "km" },
  "query": "Show me museums",
  "limit": 8
}
```
- `location` is the **centre of the search area** (the radar on the map). It starts at the
  user's position but the user can drag it elsewhere.
- `origin` *(optional)* `{ "lat", "lng" }` is **where the traveller actually is**. When present,
  `distanceMeters` / `walkMinutes` are measured from it (and may exceed the radius); venues are
  still searched within `radius` of `location`. Omit it while the radar is centred on the user.
- `location.label` optional (≤120 chars). `query` 1–200 chars.
- `radius.unit` is `km` or `mi`; the radius must be between 100 m and 50 km.
- `limit` optional, 1–20, default 8.

Response `200`:
```json
{
  "intent": { "key": "museums", "label": "Museums · today" },
  "summary": "Four museums within a 20-minute walk. The Museum of Design stays open late tonight.",
  "venues": [
    {
      "id": "ChIJ…",
      "name": "City Museum of Art",
      "kind": "Art museum",
      "blurb": "Free entry after 16:00 today. Allow 90 minutes.",
      "location": { "lat": 38.7139, "lng": -9.1334 },
      "address": "R. Example 1, Lisboa",
      "distanceMeters": 450,
      "walkMinutes": 6,
      "rating": 4.6,
      "ratingCount": 1832,
      "priceLevel": 2,
      "hours": {
        "status": "open",
        "statusText": "Open until 18:00",
        "alwaysOpen": false,
        "today": [ { "open": "10:00", "close": "18:00" } ]
      },
      "googleMapsUrl": "https://maps.google.com/?cid=…",
      "websiteUrl": null
    }
  ],
  "meta": { "radiusMeters": 2000, "candidatesChecked": 38, "providers": { "llm": "claude", "places": "google" } }
}
```
- `intent.key` ∈ `cycling | museums | eating | exploring | other`; `intent.label` is display-ready.
- `hours.status` ∈ `open | closing_soon | closed | unknown`. `closing_soon` = closes within
  90 minutes. Closed venues that are relevant are still returned (grey pins), open ones first.
- `hours.today` lists today's opening windows at the venue (may be empty = closed all day, or
  unknown when `status` is `unknown`). `close` ≤ `open` means it closes after midnight.
  Clients re-derive status locally from `today` when the user moves the time setter, and
  re-query when the date changes.
- `rating` (0–5), `ratingCount`, `priceLevel` (0–4), `websiteUrl`, `address` are nullable.
- `venues` may be empty; `summary` then explains why.

## `POST /v1/travel-times`
Real walking or driving times from the traveller to the venues on screen (Google Routes API).
Call it after a search, and again when the user flips the walk/drive toggle or their position
changes. `walkMinutes` in the search response is a straight-line estimate to show meanwhile.

Request:
```json
{
  "origin": { "lat": 38.7118, "lng": -9.13 },
  "mode": "drive",
  "destinations": [ { "id": "ChIJ…", "lat": 38.7139, "lng": -9.1334 } ]
}
```
- `origin` is the traveller's actual position (not the radar centre). `mode` ∈ `walk | drive`.
- `destinations`: 1–25, ids unique (use the venue ids).

Response `200`:
```json
{
  "mode": "drive",
  "source": "google",
  "results": [ { "id": "ChIJ…", "minutes": 7, "distanceMeters": 2890, "estimated": false } ]
}
```
- Every requested id comes back. `estimated: true` means no route was available and the value
  is a straight-line estimate (prefix it with "≈"). `source` is `google` or `estimate` (mock
  mode, Routes API off or failing). `distanceMeters` is the travelled distance for that mode.

## Rate limits (per IP)
`POST /v1/session` 10/min · `POST /v1/venues/search` 12/min · everything else 120/min.
