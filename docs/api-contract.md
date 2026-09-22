# Odyssey API contract (v1)

Single source of truth for the Laravel API (`api/`), the Nuxt web app (`web/`) and the
SwiftUI iPhone app (`ios/`). Change this file first, then the three implementations.

- Base URL (local): `http://localhost:8080`
- All bodies are JSON (`Content-Type: application/json`, `Accept: application/json`).
- Every `/v1/*` endpoint except `POST /v1/session` and `GET /v1/legal` requires
  `Authorization: Bearer <token>`.
- Anything carrying coordinates is a `POST` so locations never end up in URLs / access logs.
- Responses are `Cache-Control: no-store`. The API stores no user data.
- Distances are always metres; clients format km / mi.
- Clock times are always 24-hour `HH:mm` strings; clients format them to the user's 12h/24h
  preference (and re-derive `statusText` locally, as they already do for the time setter).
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

## `GET /v1/legal`
The About and Legal text, held server-side so the web and iPhone apps cannot drift apart. No
auth. Clients should bundle a copy of the last known response so the panel still works offline.

Response `200`:
```json
{
  "app": "Odyssey",
  "tagline": "What is open around you, right now.",
  "authors": ["Roman Javadyan", "Eugene Bednik"],
  "year": 2026,
  "copyright": "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.",
  "about": ["…paragraph…"],
  "privacy": ["…paragraph…"],
  "disclaimer": [ { "heading": "No warranty", "body": "…" } ],
  "attributions": [ { "name": "Google Maps Platform", "detail": "…" } ]
}
```
`year` and `copyright` are computed per request, so the notice stays current on its own.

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
- `radius.unit` is `km` or `mi`; the radius must be between 100 m and 100 mi (161 km).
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
      "knownFor": "Impressionist collection and rooftop view",
      "tryThis": [ { "name": "Water Lilies room", "source": "reviews" } ],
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
- `knownFor` (nullable, ≤120 chars): what the place is known or famous for — from the LLM when it
  is sure, otherwise the first clause of Google's editorial summary. It is `null` whenever that
  would only repeat `blurb`, so the two never say the same thing.
- `tryThis` (0–3 items): specific things worth trying — dishes and drinks at food places, exhibits
  or features elsewhere. **Verified, not just generated:** an item is returned only if that venue's
  own reviews / review summary / editorial text mention it (`source: "reviews"`), or — for famous
  venues with thousands of ratings — as well-established common knowledge (`source:
  "well_known"`). Anything else the model suggests is discarded, so the list is often empty. Label
  the source in the UI ("praised in reviews" / "widely known"). Review text itself is never returned
  or cached.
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

## `POST /v1/plans`
"Plan my day": the best round trip through 2–8 venues the user selected — out from where they
are, every stop once, and back, without doubling back. The LLM judges how long each stop
deserves and writes the notes; real travel times come from Google Routes; an exact optimiser
has the last word on the order (opening hours included), so the loop is never worse than optimal.

Request:
```json
{
  "origin": { "lat": 38.70, "lng": -9.14, "label": "Lisbon" },
  "localTime": "2026-09-20T10:00",
  "mode": "walk",
  "stops": [ { "id": "ChIJ…", "name": "City Museum of Art", "kind": "Art museum", "lat": 38.709, "lng": -9.128,
               "hours": { "status": "open", "alwaysOpen": false, "today": [ { "open": "10:00", "close": "18:00" } ] } } ]
}
```
- `origin` = the traveller's real position (start **and** end). `localTime` = when they set off.
- `stops`: 2–8, unique ids. Pass each venue's `hours` object straight from the search response,
  and its `address` (≤240 chars), `knownFor` (≤160 chars) and `tryThis` (as received, ≤3) — all
  optional — so the plan and the PDF can show where to go, why, and what to try. Stops echo them back.
- `timeFormat` *(optional)* `"24h"` (default) or `"12h"`: only affects clock times written into
  sentences (`warning`). `arrive`, `depart`, `startTime`… are always `HH:mm`; clients format them.

Response `200`:
```json
{
  "headline": "Museums first while they are quiet, lunch in the middle, the waterfront to finish.",
  "mode": "walk", "date": "2026-09-20", "startTime": "10:00", "endTime": "15:35", "endsNextDay": false,
  "totalMinutes": 335, "travelMinutes": 65, "visitMinutes": 270, "waitMinutes": 0, "distanceMeters": 5200,
  "stops": [ { "id": "ChIJ…", "order": 1, "name": "City Museum of Art", "kind": "Art museum",
               "location": { "lat": 38.709, "lng": -9.128 }, "travelMinutes": 12, "distanceMeters": 950,
               "arrive": "10:12", "depart": "11:42", "waitMinutes": 0, "dwellMinutes": 90,
               "note": "Start here while it is quiet.", "warning": null } ],
  "returnLeg": { "travelMinutes": 14, "distanceMeters": 1100, "arrive": "15:35" },
  "encodedPolyline": "_p~iF~ps|U…",
  "meta": { "providers": { "llm": "claude", "routing": "google", "orderedBy": "llm" } }
}
```
- `stops` are in visiting order; `travelMinutes`/`distanceMeters` describe the leg **to** that stop.
  Each stop echoes the `address` it was given (nullable).
- `warning` (nullable): "Likely closed when you get there." or a long wait for opening — show it in amber.
- `encodedPolyline` (nullable) is the road geometry of the whole loop in Google's encoded
  polyline format (precision 5). When null, draw straight segments origin → stops → origin.
- `orderedBy`: `llm` when the model's order was kept, `optimizer` when it was corrected.
- Rate-limited together with searches (12/min).

## `POST /v1/plans/pdf`
Stateless export. Send back the plan you are showing; get `application/pdf` (Nocturne-styled,
A4, `Content-Disposition: attachment; filename="odyssey-day-plan-YYYY-MM-DD.pdf"`).

Request: `{ "units": "metric" | "imperial", "timeFormat": "24h" | "12h", "locationLabel": "Lisbon", "plan": { …the /v1/plans response… } }`
Each stop is printed with its address and an "Open in Google Maps" link (built server-side from
the stop's coordinates and place id). Unknown fields are ignored; everything rendered is
validated and escaped. Errors are JSON as usual.

## Rate limits (per IP)
`POST /v1/session` 10/min · `POST /v1/venues/search` 12/min · everything else 120/min.
