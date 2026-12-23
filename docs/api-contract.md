# Odyssey API contract (v1)

Single source of truth for the Laravel API (`api/`), the Nuxt web app (`web/`) and the
SwiftUI iPhone app (`ios/`). Change this file first, then the three implementations.

- Base URL (local): `http://localhost:8080`
- All bodies are JSON (`Content-Type: application/json`, `Accept: application/json`).
- Every `/v1/*` endpoint except `POST /v1/session` and `GET /v1/legal` requires
  `Authorization: Bearer <token>`.
- Anything carrying coordinates is a `POST` so locations never end up in URLs / access logs.
- Responses are `Cache-Control: no-store`.
- Planning is anonymous and stores nothing. Signing in is needed only to **host a group trip**
  or **save a plan**; those, and the members' latest positions inside a trip, are the only
  things the API keeps. A member's position is overwritten on every ping — there is no
  movement history, by design.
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
| 401 | `sign_in_required` | the endpoint needs an account, not just a session |
| 401 | `identity_rejected` | the Apple/Google identity token did not verify |
| 401 | `not_a_member` | missing, expired or wrong-trip `X-Trip-Token` |
| 403 | `not_the_host` | only the trip's host may do that |
| 410 | `trip_ended` | the trip is gone and you were in it — see `DELETE /v1/trips/{code}` |
| 404 | `trip_not_found` | unknown **or expired** trip code (deliberately the same answer) |
| 409 | `trip_full` | the trip is at its member limit |
| 409 | `no_shared_plan` | the trip has no plan to route anybody to yet |
| 404 | `not_found` | unknown route, or location search with no match (`location_not_found`) |
| 413 | `payload_too_large` | body over 16 KB |
| 422 | `validation_failed` | `details` maps field → messages |
| 429 | `rate_limited` | `Retry-After` header is set. Trip routes are counted per member, everything else per client IP: a group travelling together shares an address, and limiting them by it would throttle the feature's whole purpose |
| 502 | `upstream_failed` | Google or the LLM provider unavailable |
| 500 | `server_error` | anything else (no internals leaked) |

## `GET /healthz`
`200 { "status": "ok" }` — no auth.

## `POST /v1/session`
Issues a short-lived anonymous token (stateless signed JWT; nothing is persisted).

Request: `{ "client": "web" | "ios" | "android" }`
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
  "contactUrl": "https://eugenebednik.com/#contact",
  "about": ["…paragraph…"],
  "privacy": ["…paragraph…"],
  "disclaimer": [ { "heading": "No warranty", "body": "…" } ],
  "attributions": [ { "name": "Google Maps Platform", "detail": "…" } ]
}
```
`year` and `copyright` are computed per request, so the notice stays current on its own.
`contactUrl` is the contact form privacy requests go to. The policy names it in its text and
clients link it; no email address is published.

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
  "limit": 8,
  "timeFormat": "24h"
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
- `timeFormat` *(optional)* `"24h"` (default) or `"12h"`, as in `POST /v1/plans`: only affects clock
  times written into sentences (`summary`, `blurb`), e.g. "3 open at 2:20 PM." Everything under
  `hours`, `statusText` included, stays `HH:mm`; clients format it.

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
- `origin` = the traveller's real position (start **and** end). `localTime` = the earliest they can
  set off; the plan may suggest leaving later (see `startTime` below).
- `stops`: 2–8, unique ids. Pass each venue's `hours` object straight from the search response,
  and its `address` (≤240 chars), `knownFor` (≤160 chars) and `tryThis` (as received, ≤3) — all
  optional — so the plan and the PDF can show where to go, why, and what to try. Stops echo them back.
- `timeFormat` *(optional)* `"24h"` (default) or `"12h"`: only affects clock times written into
  sentences (`warning`, `note`, `headline`). `arrive`, `depart`, `startTime`… are always `HH:mm`;
  clients format them.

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
- `startTime` is **the time to leave**, and clients show it as that. It can be later than the
  `localTime` asked for, never earlier: when the first stop would mean waiting at its door, the plan
  leaves later by exactly that wait instead. The first stop's `waitMinutes` is therefore always 0,
  and `totalMinutes` and `waitMinutes` do not count the time before leaving. Asked for 06:50, with a
  24-minute walk to a museum that opens at 09:00, `startTime` is `08:36` and the first `arrive` is
  `09:00`. To tell whether a plan is out of date, compare the times you asked for, not `startTime`.
- `arrive` is **when the visit starts**, not when you reach the door: a wait is already in it.
  **Never add `waitMinutes` to `arrive`.** For every stop, `arrive` = the previous `depart` (or
  `startTime`) + `travelMinutes` + `waitMinutes`, and `depart` = `arrive` + `dwellMinutes`. When
  `waitMinutes` is above 0, `arrive` is also the time the place opens. A stop with a wait, after one
  that ended at 17:50 (17:50 + 15 min on foot = at the door at 18:05, + 55 min waiting = 19:00):
  ```json
  { "name": "Old Town Grill", "travelMinutes": 15, "waitMinutes": 55, "arrive": "19:00",
    "dwellMinutes": 75, "depart": "20:15", "warning": "Opens at 19:00 — you will wait about 55 min." }
  ```
- **A visit ends when the place closes.** When at least half of the intended stay fits before closing
  time, the stay is cut to what fits: `dwellMinutes`, `depart` and every later time already follow
  from the shorter stay, and `warning` says so. When less than half fits, the place counts as closed
  for this plan: `warning` is "Likely closed when you get there." and the stay is not cut. Hours that
  are unknown, `alwaysOpen` or `00:00`–`24:00` never cut a visit.
  ```json
  { "name": "City Museum of Art", "arrive": "16:58", "dwellMinutes": 62, "depart": "18:00",
    "warning": "Closes at 18:00, so this visit is cut to 62 min." }
  ```
- `warning` (nullable) — show it in amber, as sent. One of "Likely closed when you get there.",
  "Opens at 19:00 — you will wait about 55 min." (waits of 20 minutes or more) and "Closes at 18:00,
  so this visit is cut to 62 min." A place that opens late and closes early can need the last two
  together; they then come as one string, in that order.
- The order is the one with the least time on the road and at closed doors. A visiting minute lost
  to closing time counts like a minute on the road, plus 10 for the cut itself, so an order that cuts
  nothing wins when it is about as short.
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

## Accounts

Sign-in is Apple and Google only; there is no password anywhere in Odyssey. The client obtains
an identity token from the provider and posts it here. We verify its signature against the
provider's published keys before believing any of it — an unverified token would let anyone
name any subject and become that account.

### `POST /v1/auth/sign-in`
Request: `{ "provider": "apple" | "google", "idToken": "eyJ…", "name": "Roman" }`

`name` is optional and used only when the token carries none — Apple sends a name to the client
on the first authorisation and never again.

Response `201`:
```json
{ "token": "eyJ…", "tokenType": "Bearer", "expiresAt": "2026-10-25T15:20:00Z",
  "account": { "id": "…", "displayName": "Roman", "email": "…", "provider": "apple" } }
```

The returned token is an ordinary session token that additionally carries the account, and it
lasts 30 days rather than an hour.

### `GET /v1/me` → `{ "account": { … } }`

### `DELETE /v1/me`
Erasure. The account, the trips it hosts, every member row in them and every saved plan are
deleted. `200 { "deleted": true }`.

## Group trips

A trip is a short code anyone can open. Holding the link is the only thing that grants access,
so a code is 8 characters from a 30-letter alphabet with the look-alike pairs (0/O, 1/I/L)
removed entirely. A trip expires 30 days after it is created; an expired code answers exactly
like an unknown one, so a stranger cannot learn that a code was ever real.

Membership is proved by a **trip pass** — a separate token returned when you join, sent as
`X-Trip-Token` alongside the usual session bearer. It is kept apart from the session so that
reloading, or signing in halfway through, does not turn one person into a second pin.

### `POST /v1/trips` — needs an account
Request: `{ "name": "Lisbon weekend" }`

Response `201`:
```json
{ "trip": { "code": "K7M2PQ4T", "name": "Lisbon weekend",
            "shareUrl": "https://odyssey.eugenebednik.com/t/K7M2PQ4T",
            "expiresAt": "2026-10-25T15:20:00Z", "youAreHost": true,
            "members": [ { "id": "…", "displayName": "Roman", "isHost": true, "isYou": true,
                           "sharing": false, "position": null } ] },
  "tripToken": "eyJ…" }
```

### `GET /v1/trips` — needs an account
The trips this account hosts that have not expired: `{ "trips": [ … ] }`.

### `POST /v1/trips/{code}/join` — no account needed
Request: `{ "displayName": "Eugene" }` → `201 { "trip": { … }, "tripToken": "eyJ…" }`

Joining puts a name in the list. It shares nothing: `sharing` is `false` and `position` is
`null` until the person opts in, which is a separate act.

The code is matched case-insensitively and ignores spaces and dashes, so a code read down the
phone and retyped works.

### `GET /v1/trips/{code}` — needs `X-Trip-Token`
The trip as you should see it. Each member carries `position: null` unless they are sharing
**and** have pinged recently; a pin older than `ODYSSEY_TRIP_POSITION_MAX_AGE` (default 5
minutes) is dropped, because a pin left where someone used to be sends the group to the wrong
place.

`sharedPlan` is the day plan the group has agreed on, or `null`:

```json
"sharedPlan": { "title": "Saturday in Montréal", "setBy": "Roman",
                "setAt": "2026-10-05T09:20:00Z", "plan": { "stops": [ … ] } }
```

### `PUT /v1/trips/{code}/me/position` — needs `X-Trip-Token`
Request: `{ "lat": 38.7118, "lng": -9.13, "accuracyM": 12 }`

Overwrites the one position held for you and returns the whole trip. There is no second row:
the previous value is gone, not archived.

### `DELETE /v1/trips/{code}/me/position` — needs `X-Trip-Token`
Withdraw. The coordinates are erased rather than hidden; you stay in the trip by name.

### `DELETE /v1/trips/{code}/me` — needs `X-Trip-Token`
Leave the trip entirely. Your row and your last position go.

Leaving is a decision about today rather than a door that locks: the trip carries on, the link
still works, and joining again makes a new membership under whatever name is given. The clients
remember the code and name locally so the way back is a button rather than a hope that somebody
still has the link — nothing that grants access is kept, since the pass is deleted with the row.

### `PUT /v1/trips/{code}/plan` — needs `X-Trip-Token`
Attach the day plan you are looking at to the trip, so everyone in it sees the same one.

Request: `{ "title": "Saturday in Montréal", "plan": { …the /v1/plans response… } }` → the trip,
with `sharedPlan` filled in. Each stop keeps its `arrive` and `depart` times as well as its name
and coordinates, because a member arriving late needs to know which stop the group is at *now*,
not merely where the stops are. Replaces whatever was there: a trip holds one plan, because a group
goes to one place at a time.

Any member may set it, not only the host. The trip is already a trust boundary — anyone with the
link is in it — and a plan that only the host can change is a plan nobody else can fix. Who set
it is recorded and shown, so a surprise change has a name on it.

### `POST /v1/trips/{code}/me/route` — needs `X-Trip-Token`
Your own way to where the group is going.

A trip's plan belongs to whoever made it: it is a loop from *their* starting point, and its
geometry is wrong for anybody standing somewhere else. This answers the question a member
actually has — "where am I supposed to be, and how do I get there from here?"

Request: `{ "origin": { "lat": 45.51, "lng": -73.56 }, "mode": "walk" | "drive",
"localTime": "2026-10-08T14:20", "stopIndex": 2 }`

`localTime` is the member's own clock, as everywhere else. Without `stopIndex` the server picks
the stop the group is due at now or next, from the plan's own timetable, also when that runs past
midnight — the rule lives here so three clients cannot each decide it differently. With `stopIndex` it routes to that stop instead,
which is what tapping a different stop in the itinerary does.

Response `200`:
```json
{
  "stop": { "index": 1, "name": "Mount Royal", "lat": 45.5048, "lng": -73.5878,
            "arrive": "10:12", "depart": "11:42" },
  "minutes": 14, "distanceMeters": 1120, "estimated": false,
  "encodedPolyline": "ki}tGvdmc…"
}
```

`encodedPolyline` is this member's route and nobody else's (precision 5, or `null` — draw a
straight line then). `estimated: true` means no route came back and the numbers are a
straight-line guess. `409 no_shared_plan` if the trip has no plan to go to yet.

### `DELETE /v1/trips/{code}/plan` — needs `X-Trip-Token`
Takes the plan off the trip and returns it. The plan itself is not deleted anywhere else; this
only unshares it.

### `DELETE /v1/trips/{code}` — host only
Ends the trip early, deleting every member and position with it. `200 { "ended": true }`.

Everyone else finds out on their next request: once the trip is gone, a member holding a valid
pass for **that** code gets `410 trip_ended` instead of the usual `404`, and the clients turn
that into "the host ended this trip" rather than letting the map quietly empty.

Nothing is stored to make that possible, which is the point — the rows really are deleted. The
pass itself is the evidence: it names the trip it was minted for (`cod`) and expires with it, so
a pass that still verifies while its trip is missing can only mean the trip was ended early.
Anyone without such a pass still gets the same `404` as for a code that never existed, so this
tells a stranger nothing.

One consequence worth knowing, because it looks like a bug and is not: a pass minted **before
`cod` existed** cannot be matched to the code being asked about, so its holder gets the generic
`404` rather than the notice. It corrects itself — every pass issued since carries `cod`, and the
old ones expire with the trips they were minted for — so this is a wrinkle with a deadline rather
than something to build machinery for.

## Saved plans

### `POST /v1/plans/saved` — needs an account
Request: `{ "title": "Saturday in Alfama", "plan": { "stops": [ { "name": "…", "lat": 0, "lng": 0 } ] } }`
→ `201 { "plan": { "id": "…", "title": "…", "savedAt": "…", "plan": { … } } }`

### `GET /v1/plans/saved` → `{ "plans": [ … ] }`
### `DELETE /v1/plans/saved/{id}` → `{ "deleted": true }`
A plan belonging to another account answers `404`, not `403`.

## Shared plans

A day plan sent as a link: `https://odyssey.eugenebednik.com/p/{id}`. The apps open it in the
app, and anyone without the app gets the website's read-only page. No account is needed to make
one or to open one. Pressing Share is the request to keep it, and nothing is stored before that.

What is kept is only what the person receiving the link needs: the title, the date and travel
mode, and each stop's name, kind, coordinates and arrive and depart times. **Never the sharer's
starting point**, never the route geometry that would reveal it, and nothing that identifies
them. The server rebuilds the plan from those fields, so anything else posted is dropped rather
than stored. A shared plan is deleted 30 days after it is made.

### `POST /v1/plans/shared`
Request:
```json
{ "title": "Museums · Sat 19 Dec",
  "plan": { "date": "2026-12-19", "mode": "walk",
            "stops": [ { "name": "Museu do Fado", "kind": "Museum", "lat": 38.7118, "lng": -9.1264,
                         "arrive": "10:00", "depart": "11:15" } ] } }
```
`title` up to 80 characters. 1 to 25 stops. `date` (`YYYY-MM-DD`), `mode` (`walk` | `drive`),
`kind`, `arrive` and `depart` (`HH:MM`) are optional.

Response `201`:
```json
{ "sharedPlan": { "id": "K7M2PQ4TXH", "shareUrl": "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH",
                  "expiresAt": "2027-01-19T10:00:00Z" } }
```
The id is 10 characters from the trip-code alphabet: unguessable, and nothing can be misread
when it is read aloud. Rate-limited like a search.

### `GET /v1/plans/shared/{id}`
Response `200`:
```json
{ "sharedPlan": { "id": "K7M2PQ4TXH", "title": "Museums · Sat 19 Dec",
                  "shareUrl": "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH",
                  "sharedAt": "2026-12-20T10:00:00Z", "expiresAt": "2027-01-19T10:00:00Z",
                  "plan": { "date": "2026-12-19", "mode": "walk", "stops": [ … ] } } }
```
An expired id and one that never existed get the same answer: `404 shared_plan_not_found`.

## Links

The share links the apps hand out are web addresses, so they work for everyone. A phone with
Odyssey installed opens them in the app instead:

| Path | Opens |
| --- | --- |
| `/t/{code}` | the group trip, at "Join trip" when this device is not in it yet |
| `/p/{id}` | the shared plan, read-only, with "Start a group trip" |

The website serves the two files that let the phones claim those paths, as JSON with no redirect:
`/.well-known/apple-app-site-association` (the iPhone app, `TEAMID.com.eugenebednik.odyssey`)
and `/.well-known/assetlinks.json` (the Android app, `com.eugenebednik.odyssey` and its Play
signing key's SHA-256). Both are read from the web server's environment, so a new key needs no
code change.

## Rate limits (per IP)
`POST /v1/session` 10/min · `POST /v1/venues/search` 12/min · everything else 120/min.
