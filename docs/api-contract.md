# Odyssey API contract (v1)

Single source of truth for the Laravel API (`api/`), the Nuxt web app (`web/`), the SwiftUI iPhone
app (`ios/`) and the Compose Android app (`android/`). Change this file first, then the
implementations.

- Base URL (local): `http://localhost:8080`
- All bodies are JSON (`Content-Type: application/json`, `Accept: application/json`).
- Every `/v1/*` endpoint except `POST /v1/session` and `GET /v1/legal` requires
  `Authorization: Bearer <token>`.
- Anything carrying coordinates is a `POST` so locations never end up in URLs / access logs.
- Responses are `Cache-Control: no-store`, except `GET /v1/legal`.
- Planning is anonymous and stores nothing here. The clients keep the picked places and the finished
  day **on the device itself**, so that a reload or closing the app does not lose them; keeping them
  sends nothing to this API, and nothing below is for it. Signing in is needed only to **host a group
  trip**. Accounts, trips, the members' latest positions inside a trip and days sent as a link are the
  only things the API stores (and days kept in an account before December 2026, see "Saved plans"). A member's position is overwritten on every ping — there is
  no movement history, by design.
- Distances are always metres; clients format km / mi.
- Clock times are always 24-hour `HH:mm` strings; clients format them to the user's 12h/24h
  preference (and re-derive `statusText` locally, as they already do for the time setter).
- `localTime` is the **wall-clock time at the searched location**, `YYYY-MM-DDTHH:mm`, no
  offset. "Now" is the clock at that place, not the visitor's: take the zone from `timeZone` in
  `POST /v1/context`, and use the device clock only while that is unknown or `null`. The visitor
  can choose another time. Opening hours are evaluated against it in the venue's own local time.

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
| 409 | `trip_over` | the trip is over, so no position is taken and no way to the group is worked out any more. Not a failure: see "When a trip is over" |
| 410 | `saving_ended` | days are no longer kept in an account, see "Saved plans" |
| 409 | `no_shared_plan` | the trip has no plan to route anybody to yet |
| 404 | `not_found` | unknown route, or location search with no match (`location_not_found`) |
| 413 | `payload_too_large` | body over 32 KB |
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
The About and Legal text, held server-side so the clients cannot drift apart. No auth. Every client
ships with a copy and keeps the last one it loaded, so that the pages open at once and work offline.

`updated` is the day the texts last changed. A client shows the newest it has: a stored or received
text with an earlier `updated` than its own copy, or with none, is not used. `Cache-Control` is
`public, no-cache` with an `ETag`: a copy may be kept, but is asked for again each time, which costs a
`304` while nothing has changed.

Response `200`:
```json
{
  "app": "Odyssey",
  "tagline": "What is open around you, right now.",
  "authors": ["Roman Javadyan", "Eugene Bednik"],
  "updated": "2026-12-23",
  "year": 2026,
  "copyright": "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.",
  "contactUrl": "https://eugenebednik.com/#contact",
  "about": ["…paragraph…"],
  "privacy": { "summary": ["…paragraph…"], "sections": [ { "heading": "Your rights", "body": "…" } ] },
  "cookies": { "summary": ["…paragraph…"], "items": [ { "name": "odyssey.prefs", "kind": "…", "purpose": "…", "retention": "…" } ] },
  "disclaimer": [ { "heading": "No warranty", "body": "…" } ],
  "attributions": [ { "name": "Google Maps Platform", "detail": "…" } ]
}
```
The website shows `about`, `privacy`, `cookies`, and `disclaimer` with `attributions` (as "Terms") on
pages of their own. `year` and `copyright` are computed per request, so the notice stays current on its own.
`contactUrl` is the contact form privacy requests go to. The policy names it in its text and
clients link it; no email address is published.

## `POST /v1/locations/search`
Manual location entry (State A — location gate).

Request: `{ "query": "Lisbon Alfama" }` (2–120 chars)
Response `200`:
```json
{ "results": [
  { "label": "Springfield", "detail": "Illinois, United States", "city": "Springfield", "lat": 39.7817, "lng": -89.6501 },
  { "label": "Springfield", "detail": "Missouri, United States", "city": "Springfield", "lat": 37.2090, "lng": -93.2923 } ] }
```
- Up to 5 results, best first. Empty match → `404 location_not_found`.
- `city` is the town/city part of the label (nullable).
- `label` names an area people know. In Japan that is the district ("Ueno · Taito City"), never the block or
  the building, which Google calls sublocalities as well.
- `detail` (nullable) says which one it is: the region and the country, without what the label already
  says. When two results would still read the same, the county or district comes first ("Bucks County,
  Pennsylvania, United States"), and if that is no help either it is the whole address. No two results
  read the same: a place that came twice is listed once. With more than one result, show the label with
  `detail` under it and let the person choose; with one, there is nothing to ask.

## `POST /v1/locations/reverse`
Names a device fix for the location pill.

Request: `{ "lat": 38.7118, "lng": -9.13 }`
Response `200`: `{ "location": { "label": "Alfama · Lisbon", "city": "Lisbon", "lat": 38.7118, "lng": -9.13 } }`
If nothing is found the label falls back to `"38.7118, -9.1300"` and `city` is `null`.

## `POST /v1/context`
The weather and daylight line, and the clock at the place.

Request: `{ "location": { "lat": 38.7118, "lng": -9.13 }, "localTime": "2026-09-20T14:20" }`
Response `200`:
```json
{
  "weather": { "temperatureC": 22.0, "temperatureF": 71.6, "condition": "Clear" },
  "daylight": { "sunrise": "07:21", "sunset": "19:48", "remainingMinutes": 328 },
  "timeZone": "Europe/Lisbon"
}
```
`weather`, `daylight` and `timeZone` are each nullable: leave out what is null. `timeZone` is an IANA
name, and it is what "now" at the place is worked out from (see `localTime` at the top). An answer without
it is not kept on the server: ask again when you need the clock the next time, and do not keep it either.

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
        "today": [ { "open": "10:00", "close": "18:00" } ],
        "week": [ { "date": "2026-09-20", "windows": [ { "open": "10:00", "close": "18:00" } ] },
                  { "date": "2026-09-21", "windows": [] } ],
        "usual": [ { "weekday": 1, "windows": [] },
                   { "weekday": 2, "windows": [ { "open": "10:00", "close": "18:00" } ] } ]
      },
      "googleMapsUrl": "https://maps.google.com/?cid=…",
      "websiteUrl": null
    }
  ],
  "meta": { "radiusMeters": 2000, "candidatesChecked": 38, "providers": { "llm": "claude", "places": "google" } }
}
```
- `intent.key` ∈ `cycling | museums | eating | exploring | other`; `intent.label` is display-ready.
- `kind` says what the place is, in a few words, never what it costs: `priceLevel` (1 to 4, nullable) is a
  field of its own, and nobody knows the currency.
- `hours.status` ∈ `open | closing_soon | closed | unknown`. `closing_soon` = closes within
  90 minutes. Closed venues that are relevant are still returned (grey pins), open ones first.
- `hours.today` lists the opening windows of the asked date (may be empty = closed all day, or
  unknown when `status` is `unknown`). `close` ≤ `open` means it closes after midnight.
- `hours.statusText` says when the opening that is going on really ends. "Open until 24:00" is only said
  when the next date does not begin open: a bar that closes at two reads "Open until 02:00", and a place
  open around the clock today and tomorrow, but not all week, "Open past midnight". `closing_soon` goes by
  the same end.
- `hours.week` holds the windows of **7 dates, from the asked date on**, in order, holidays included
  (shortened in the example above). `hours.usual` holds those of an ordinary week: 7 entries,
  `weekday` 1 = Monday to 7 = Sunday. Both are `null` when the hours are unknown; `usual` alone can be
  `null` too. Empty `windows` means closed that day. Every date and weekday reads exactly like
  `today`, and the first entry of `week` is `today`: a bar open from 18:00 to 02:00 has
  `18:00`–`02:00` on the evening it opens **and** `00:00`–`02:00` on the date after, so one entry is
  enough to tell whether it is open at any minute of that date.
- `hours.alwaysOpen` is `true` only when the place is open around the clock on **all 7 dates** of `week`.
  A place that never shuts but takes Christmas off is `false` in that week, open `00:00`–`24:00` on the
  other dates and empty on that one. What is known of a date itself always comes before `alwaysOpen`.
- **A new date or time needs no new search.** Clients work out status and order again from the hours
  they hold: the entry with that date in `week`, else its weekday in `usual`, else unknown. A venue
  without `week` (an older server) is the one reason to search again on a new date.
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
- `rating` (0–5), `ratingCount`, `priceLevel` (0–4), `googleMapsUrl`, `websiteUrl`, `address` are
  nullable. A place without a `googleMapsUrl` can be picked and planned like any other: only that link is
  left out.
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
- `stops`: 2–8 (1–8 with `keepOrder`), unique ids. Of each venue's `hours` send three things: `status`
  (`unknown`, or left out, means "hours not known": the stop is never called closed), `alwaysOpen` and
  `today`, **the windows of the date being planned**, which for another day than the one searched come
  from `week` / `usual`. `closed` with an empty `today` means closed that day, whatever `alwaysOpen`
  says. Leave `week` and `usual` out: they are not read, and only make the request big. `address` (≤240 chars), `knownFor` (≤160 chars) and `tryThis` (as received,
  ≤3) are optional; send them so the plan and the PDF can show where to go, why, and what to try. Stops
  echo them back.
- `stops[].dwellMinutes` *(optional, whole number, 15–480)* is the stay the person chose. It wins over
  the advice, with and without `keepOrder`, and is cut at closing time like any other.
- `keepOrder` *(optional, default false)*: see "A day changed by hand" below.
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
               "arrive": "10:12", "depart": "11:42", "waitMinutes": 0, "dwellMinutes": 90, "intendedMinutes": 90,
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
- **A visit ends when the place closes.** A stay that does not fit before closing time is cut to what
  is left: `dwellMinutes`, `depart` and every later time already follow from the shorter stay, and
  `warning` says so. Hours that are unknown, `alwaysOpen` or `00:00`–`24:00` never cut a visit.
  `intendedMinutes` is the stay that was meant before any cut, and equals `dwellMinutes` when nothing
  was cut. It is the number to send back as `dwellMinutes`, so that a visit that was cut gets its full
  length again when the day changes.
  ```json
  { "name": "City Museum of Art", "arrive": "16:58", "dwellMinutes": 62, "intendedMinutes": 90,
    "depart": "18:00", "warning": "Closes at 18:00, so this visit is cut to 1 h 2 min." }
  ```
- When less than half of the intended stay is left on arrival, the stop is a bad choice: the order
  avoids it if any other order can. A place that is closed on arrival is a worse one: a day with a short
  visit in it is always taken before a day with a closed door, and no rule about meals changes that.
  Where no order can avoid the short visit, the warning puts it plainly:
  ```json
  { "name": "City Museum of Art", "arrive": "17:30", "dwellMinutes": 30, "intendedMinutes": 90,
    "depart": "18:00", "warning": "Closes at 18:00, only 30 min after you get there." }
  ```
- `warning` (nullable) — show it in amber, as sent. One of:
  - "Likely closed when you get there." Only for a place whose hours say it is closed on arrival. The
    stay is not cut, because there is nothing to cut it to.
  - "Opens at 19:00 — you will wait about 55 min." Waits of 20 minutes or more.
  - "Closes at 18:00, so this visit is cut to 1 h 2 min." At least half of the stay fits. Nothing is said
    about a loss of up to 10 minutes that is no more than a quarter of the stay.
  - "Closes at 18:00, only 30 min after you get there." Less than half of it fits.

  Times of an hour or more read "4 h 26 min".

  A place that opens late and closes early can need the second and one of the last two together; they
  then come as one string, in that order. After a wait the last one reads "Closes at 12:30, only 30 min
  after it opens."
- **Nobody waits for hours outside a place that is open.** A visit normally starts at the first opening
  from which at least half of the stay fits. When that would mean waiting over an hour longer than the
  opening before it, the visit starts at that one and is shorter, as long as at least 15 minutes, the
  shortest stay there is, are left in it: a restaurant open 12:00–14:00 and 18:00–23:00 that is reached
  at 13:30 gives a lunch until 14:00, with the warning, not a dinner. Reached at 13:50 it is the dinner.
  An opening with less than 15 minutes left in it counts only when there is no other.
- The order is the one with the least time on the road and at closed doors. A visiting minute lost
  to closing time counts like a minute on the road, plus 10 for the cut itself, so an order that cuts
  nothing wins when it is about as short. Lunch and dinner go to meal times where they can: a meal that
  starts outside 11:15–14:30 and 17:30–21:00 counts 45 minutes extra. Two meals want 3 hours between the
  end of one and the start of the next: each minute less counts as one more.
- `encodedPolyline` (nullable) is the road geometry of the whole loop in Google's encoded
  polyline format (precision 5). When null, draw straight segments origin → stops → origin.
- `orderedBy`: `llm` when the model's order was kept, `optimizer` when it was corrected, `person` with
  `keepOrder`.
- Rate-limited together with searches (12/min), except with `keepOrder: true`: see below.

### A day changed by hand

Someone made a stay longer, moved a stop or took one out. Send the day as it should be, with
`keepOrder: true`:

```json
{ "origin": { "lat": 40.7233, "lng": -74.0, "label": "SoHo, New York" },
  "localTime": "2026-12-23T12:40", "mode": "walk", "timeFormat": "12h",
  "keepOrder": true,
  "stops": [ { "id": "ChIJ…a", "name": "Mercer Museum of Modern Design", "kind": "Design museum",
               "lat": 40.7249, "lng": -73.9969, "dwellMinutes": 75,
               "hours": { "status": "open", "alwaysOpen": false, "today": [ { "open": "10:00", "close": "18:00" } ] } } ] }
```

- The stops are visited **in the order given**, and no model is asked. 1–8 stops.
- Everything else is as above: the visit is cut at closing time, a wait at the first door becomes a
  later `startTime`, the warnings and `timeFormat` are the same.
- Send every stop's stay from the day on screen as `dwellMinutes` (its `intendedMinutes`, or the new
  number the person chose). A stop without one gets the default for its kind of place.
- The answer has the same shape. `headline` and `meta.providers.llm` are `null`,
  `meta.providers.orderedBy` is `"person"` and every `note` is `""`: keep the notes you have, by `id`.
- It has a limit of its own, 40/min per IP, so changing a day never uses up the searches.
- It is quick: travel times are kept for 15 minutes, so a longer stay asks nobody for anything, and a
  moved or removed stop asks for one new route.

## `POST /v1/plans/pdf`
Stateless export. Send back the plan you are showing; get `application/pdf` (A4, made to be printed:
dark on white, `Content-Disposition: attachment; filename="odyssey-day-plan-YYYY-MM-DD.pdf"`). It
speaks as the Day screen does: "Wed, Dec 23", "Leave SoHo at 12:40 PM", "Back in SoHo at 5:45 PM".

Request: `{ "units": "metric" | "imperial", "timeFormat": "24h" | "12h", "locationLabel": "Lisbon", "plan": { …the /v1/plans response… } }`
1–8 stops; `headline` may be `null`, as it is for a day changed by hand. Each stop is printed with its
address and an "Open in Google Maps" link (built server-side from the stop's coordinates and place
id). `locationLabel` may be left out, `null` or `"My day"` when the start has no name. Names,
addresses, `headline`, `note`, `knownFor` and `tryThis` are printed without the signs the PDF cannot
write (Chinese, Japanese, Korean, Arabic, Hebrew and others). A line of which no word is left is left
out, and a stop whose name has none is called by its `kind`. Unknown fields are ignored; everything rendered is validated and escaped. Errors are JSON as usual.

## Accounts

Sign-in is Apple and Google only (the website and the iPhone app offer both, the Android app Google
only); there is no password anywhere in Odyssey. The client obtains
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
  "account": { "id": "…", "displayName": "Roman", "email": "…", "provider": "apple" }, "confirmsWithApple": true }
```

The returned token is an ordinary session token that additionally carries the account, and it
lasts 30 days rather than an hour. `confirmsWithApple` is explained under `GET /v1/me`.

### `GET /v1/me` → `{ "account": { … }, "confirmsWithApple": true }`
`confirmsWithApple` is `true` for an account from Apple when the API can end its Sign in with Apple. Then
deleting the account starts with Apple asking once more who this is (below). Absent or `false`: it does not.

### `DELETE /v1/me`
Erasure. The account, the trips it hosts, every member row in them and every saved plan are deleted,
and so is the person's own row, with their name and last position, in every trip they joined while
signed in. A day they added to such a trip stays for the others, and `setBy` then reads
`someone who left`. `200 { "deleted": true }`, and for an account from Apple `"signInEnded": true` or `false`.

Request *(optional)*: `{ "tripTokens": ["eyJ…", "eyJ…"], "apple": { "authorizationCode": "c1…", "identityToken": "eyJ…" } }`.

**Ending Sign in with Apple.** Apple asks that an app which deletes an account also ends its place in the
person's list of apps. That takes a fresh code of Apple's, good once and for five minutes, because the API
keeps no token of theirs. With `confirmsWithApple` the client asks Apple first, as for signing in, and sends
what comes of it as `apple`. Whoever closes Apple's window has thought better of it: nothing is sent, and
nothing is deleted. When Apple cannot be reached, the client sends the request without `apple`. What is
wrong with `apple` never stops the deletion. `signInEnded: false` means that Odyssey may still be in that
list, and the client then says where to take it off: https://support.apple.com/en-us/102571.

`tripTokens` are the trip passes this device holds, at most 50
(more is a `422`, and nothing is deleted).

A membership from before signing in belongs to nobody's account; only the pass says whose it is. So the
client sends the passes along, and the server takes the person out of those trips in the same step as the
account: everything goes, or nothing does. There is nothing to leave afterwards, and no
`DELETE /v1/trips/{code}/me` to send. A pass that is expired, broken, of another kind, for a trip that
is gone, or for the row of somebody else's account is passed over and never stops the deletion. Without a
body only the account and what belongs to it goes.

What an answer other than `200` means to a client that sent its **sign-in** token:

- `401 sign_in_required`: the account does not exist any more. An earlier request got through and its
  answer was lost. Treat it as deleted, with the same clean-up and the same words.
- `401 token_expired`: the sign-in has run out, and **the account is still there**. Do not get an
  anonymous session and try again, as for other requests: that one would be answered
  `sign_in_required` too, and look like a deletion that never happened. Ask the person to sign in again.
- Any other error answer: nothing was deleted. Say that the account is still there.
- No answer at all: it is not known. Keep everything, treat it as a failure, and let the next try tell.

## Group trips

A trip is a short code anyone can open. Holding the link is the only thing that grants access,
so a code is 8 characters from a 30-letter alphabet with the look-alike pairs (0/O, 1/I/L)
removed entirely. A trip is deleted 30 days after its last day (`expiresAt`), or 30 days after it was
started when it has no last day; an expired code answers exactly like an unknown one, so a stranger
cannot learn that a code was ever real.

Membership is proved by a **trip pass** — a separate token returned when you join, sent as
`X-Trip-Token` alongside the usual session bearer. It is kept apart from the session so that
reloading, or signing in halfway through, does not turn one person into a second pin.

A pass ends when the trip is deleted (`expiresAt`). When that day moves, the next answer with a `trip` to
each member carries a **new `tripToken`** beside it, for that member only. Keep it in place of the old one;
nobody has to join again. The routes that answer like this: `GET`, `PATCH /v1/trips/{code}`, `PUT` and
`DELETE …/plan`, `PUT` and `DELETE …/me/position`. No `tripToken` in the answer: the pass is still right.

### When a trip is over

A trip has a **last day**, and it is over at one moment for everybody, wherever they or their phones are.
It is not over because one of its days is. The server works the moment out and sends it with every trip:

| Field of `trip` | |
| --- | --- |
| `lastDay` | `YYYY-MM-DD`, or `null` when none is set. A date at the place: show it as it is, in every country |
| `timeZone` | the zone that date is in, or `null`. Which date it is "today" for the last day is asked there |
| `endsAt` | the instant the trip is over (UTC). Never `null`: without a last day it is `expiresAt` |
| `over` | whether that instant has passed, by the server's clock |
| `now` | the server's time as it answered (UTC). A phone's clock may be wrong: measure `endsAt` against this |

- `endsAt` is the end of the last day (24:00) on the clock of `timeZone`. When the day shared for that date
  goes on past midnight, it is the end of its last stop (no later than the end of the day after).
- `timeZone` is that of the day sent last, also after that day was taken off. Until a day with a zone was
  sent, it is the one the trip was started with. A day whose zone is not known never replaces it.
- `endsAt` is worked out anew whenever the day or the last day changes, and `expiresAt` with it: 30 days
  after `endsAt`, earlier or later than before.
- **At that instant** clients stop sending and take everyone off their map by themselves. The server takes
  no more positions (`409 trip_over`), shows none, and erases those it holds: at the next request for the
  trip, or within a minute by itself. The API does not sleep while it holds a position (`docs/deploy-fly.md`);
  if that fails it is woken every hour, so that is a few hours later at most. `sharing` is then `false` for everyone.
- The invite is dead for whoever is not in the trip yet: `join` and `open` answer `404 trip_not_found`.
  Somebody whose account is in the trip can still open it on another device.
- When the last day moves, or a later day is added, the trip goes on (`over: false`). That puts nobody back
  on the map: everyone turns sharing on again.
- A trip **without a last day** (started before this existed, or by an older app) is as it was: over, and
  gone, 30 days after it was started, unless the host sets one.

### Reporting, blocking and removing somebody

Anyone with the link can join under any name, so a group needs ways to deal with somebody who should not be
there. Four things, all of them additions: an older app does not see them and goes on working.

- **Report** (every member): tells the organizer, the person who started the trip, that something is wrong
  with a person or with the day. The organizer reads what was reported and why, never by whom.
- **Block** (every member, for themselves): the two do not see each other on the map any more. The other one
  is not told; for them this person is simply not on the map.
- **Remove** (the organizer): the person is out of the trip at once, with their name and position, and the
  invite closes, because a guest can only be kept out by a link that lets nobody in.
- **Open the invite again** (the organizer), when new people are to join.

| Field of `trip` | |
| --- | --- |
| `inviteOpen` | whether somebody new can join. `false` after a removal, until the organizer opens it again |
| `members[].blocked` | whether **you** have blocked this person. `position` is then `null` and `sharing` `false` |
| `members[].reports` | for the organizer only: the reasons this person was reported for, each once. Absent when there are none, and always absent for everybody else |
| `sharedPlan.reports` | the same for the day on the trip |

`reason` is one of `unkind` (unkind or threatening), `offensive` (an offensive name or words), `stranger`
(nobody knows this person) and `other`. There is no free text: it would be one more thing that somebody has
to read, and that has to be kept.

Clients show a reason they do not know as `other`.

What is kept: who reported or blocked whom in this trip, the reason and nothing else. A report goes when the
organizer has dealt with it, a report about a day with that day, and all of it when one of the two leaves or
the trip is deleted.

### `POST /v1/trips/{code}/members/{id}/reports` — needs `X-Trip-Token`
Request: `{ "reason": "offensive" }` → the trip. Reporting the same person again replaces the reason.
`409 organizer_reported` when it is about the organizer, who would be the one to read it: "The organizer
cannot be reported to themselves. Block them, leave the trip, or write to us." `422` on `reason` for one
that is not in the list, or for oneself. `404 not_in_trip` for somebody who is not in the trip any more.

### `POST /v1/trips/{code}/plan/reports` — needs `X-Trip-Token`
The same for the day on the trip. `409 no_shared_plan` without one. When it is the organizer who added it,
this is taken as well: the day is theirs to take off, whoever added it.

### `DELETE /v1/trips/{code}/members/{id}/reports`, `DELETE /v1/trips/{code}/plan/reports` — organizer only
Everything is fine: forgets the reports about this person, or about the day. → the trip.

### `PUT /v1/trips/{code}/members/{id}/block`, `DELETE …/block` — needs `X-Trip-Token`
Blocks this person for you, or takes that back. → the trip. Works for the organizer too. `422` for oneself.

### `DELETE /v1/trips/{code}/members/{id}` — organizer only
Removes this person: their row, name and position go, `setBy` of a day they added reads `someone who left`,
and `inviteOpen` is `false` in the answer. Somebody who was signed in cannot come back with that account
either, also after the invite was opened again; a guest cannot be told apart from anybody else. Their app
gets `404 not_a_member` with its next request. `422` for the organizer: that is `DELETE /v1/trips/{code}`.

While the invite is closed, `join` and `open` answer `404 trip_not_found` to whoever is not in the trip, as
for one that is over: a link says nothing about why it leads nowhere. Whoever is in the trip stays in it.

### `POST /v1/trips` — needs an account
Request: `{ "name": "Lisbon weekend", "lastDay": "2026-09-27", "timeZone": "Europe/Lisbon" }`

- `lastDay` *(optional)*: today or later, at most 365 days ahead, on the clock of `timeZone`. Yesterday is
  taken too, for a night out that is still going on. Anything else is a `422` on `lastDay`.
- `timeZone` *(IANA name, required with `lastDay`)*: that of the place, or of the device while the place's
  is not known.

Response `201`:
```json
{ "trip": { "code": "K7M2PQ4T", "name": "Lisbon weekend",
            "shareUrl": "https://odyssey.eugenebednik.com/t/K7M2PQ4T",
            "lastDay": "2026-09-27", "timeZone": "Europe/Lisbon",
            "endsAt": "2026-09-27T23:00:00Z", "over": false, "now": "2026-09-25T15:20:00Z",
            "expiresAt": "2026-10-27T23:00:00Z", "youAreHost": true,
            "members": [ { "id": "…", "displayName": "Roman", "isHost": true, "isYou": true,
                           "sharing": false, "position": null } ] },
  "tripToken": "eyJ…" }
```

### `GET /v1/trips` — needs an account
The trips this account hosts that have not expired, those that are over included: `{ "trips": [ … ] }`.

### `GET /v1/trips/{code}/open` — no account, no pass
Is this invite still alive? Ask before showing the page that asks for a name.

`200 { "open": true }`, or `404 trip_not_found` for a trip that is over, has ended, has expired or never
existed: the same answer for all of them. It says nothing else, not the trip's name, its host or how many
people are in it, so it tells a stranger no more than trying to join does. A trip that is full is open;
joining it answers `409 trip_full`.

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
place, and it is erased soon after, at any time of the trip. `sharing` stays `true` then: that person
has not switched it off, and their next position counts.

`sharedPlan` is the day plan the group has agreed on, or `null`:

```json
"sharedPlan": { "title": "Saturday in Montréal", "setBy": "Roman",
                "setAt": "2026-10-05T09:20:00Z",
                "plan": { "date": "2026-10-10", "mode": "walk", "timeZone": "America/Toronto", "stops": [ … ] } }
```

### `PATCH /v1/trips/{code}` — host only
`{ "inviteOpen": true }` opens the invite again, or closes it (`false`). It can come with the last day or
alone; one of the two must be there.

Changes the last day, also of a trip that is over or that has none. Request:
`{ "lastDay": "2026-09-28", "timeZone": "Europe/Lisbon" }` → the trip. The rules for `lastDay` are those of
`POST /v1/trips`; it can move in both directions. `timeZone` is used only while the trip has none of its own
(without either it is a `422` on `timeZone`), so a host far away does not change the clock of the trip: send
the device's when the trip's is `null`. Anybody but the host gets `403 not_the_host`.

### `PUT /v1/trips/{code}/me/position` — needs `X-Trip-Token`
Request: `{ "lat": 38.7118, "lng": -9.13, "accuracyM": 12 }`

Overwrites the one position held for you and returns the whole trip. There is no second row:
the previous value is gone, not archived. `409 trip_over` once the trip is over: "The trip is over. Nobody
is on the map any more."

### `DELETE /v1/trips/{code}/me/position` — needs `X-Trip-Token`
Withdraw. The coordinates are erased rather than hidden; you stay in the trip by name.

### `DELETE /v1/trips/{code}/me` — needs `X-Trip-Token`
Leave the trip entirely. Your row, your name and your last position go. A day you added stays for the
others, and `setBy` then reads `someone who left`.

Leaving is a decision about today rather than a door that locks: the trip carries on, the link
still works, and joining again makes a new membership under whatever name is given. The clients
remember the code and name locally so the way back is a button rather than a hope that somebody
still has the link — nothing that grants access is kept, since the pass is deleted with the row.

### `PUT /v1/trips/{code}/plan` — needs `X-Trip-Token`
Attach the day plan you are looking at to the trip, so everyone in it sees the same one.

Request:
```json
{ "title": "Saturday in Montréal",
  "plan": { "date": "2026-10-10", "mode": "walk", "timeZone": "America/Toronto",
            "startTime": "10:00",
            "stops": [ { "name": "Mount Royal", "kind": "Park", "lat": 45.5048, "lng": -73.5878,
                         "arrive": "10:12", "depart": "11:42" } ] } }
```
→ the trip, with `sharedPlan` filled in. Each stop keeps its `arrive` and `depart` times as well as its
name and coordinates, because a member arriving late needs to know which stop the group is at *now*,
not merely where the stops are. Replaces whatever was there: a trip holds one plan, because a group
goes to one place at a time.

- 1–25 stops; only `name`, `lat` and `lng` are required. These fields are kept and nothing else is: a
  route or a starting point posted with them is dropped, as it is for a plan shared as a link.
- `timeZone` *(optional)* is the IANA name of the zone **the plan is in** (`timeZone` from
  `POST /v1/context`), not the sender's. It is kept with the plan and comes back with it, and it is
  what decides which stop is next: see `me/route`. An unknown name is a `422`. When the zone of the place is
  not known, send the trip's, and the device's only while that is `null` too: the zone sent with a `date`
  becomes the clock of the trip, and a guess must not replace what is known.
- Without a `timeZone`, or with `null` (older apps), the day is read by the clock the trip has, and
  `sharedPlan` brings it back with that zone. Only while the trip has none either does it stay without one.
- `date` *(optional)* is the day the plan is for. Send it: without it the times are read as today's.
- A plan with a `date` and a `timeZone` sets the clock of the trip, and a `date` after the trip's last day
  moves the last day there. It never makes the trip shorter, and it gives none to a trip without one. More
  than 365 days ahead is then a `422` on `plan.date`. Without a `date` (older apps) neither changes.
- `startTime` *(optional, `HH:mm`)* is when the day sets off, as in the answer of `POST /v1/plans`. It
  says no place. Send it: the times climb from there, and only it tells that the first stop of a day
  that sets off at 23:55 is on the next morning.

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

Without `stopIndex` the server picks the stop the group is due at now or next, from the plan's own
timetable, also when that runs past midnight — the rule lives here so three clients cannot each decide
it differently. **"Now" is the clock at the place of the plan**: when the plan has a `timeZone` the
server reads the time there itself and `localTime` is not used, so a member whose phone is still on
the time at home is sent to the same stop as everybody else. Only for a plan without a `timeZone` does
`localTime`, the clock of the device that asks, decide. `localTime` is always required, because the
client cannot know which of the two it will be. When the plan has a `date`, a day still to come
answers with its first stop and a day that is over with its last. With `stopIndex` it routes to that
stop instead, which is what tapping a different stop in the itinerary does.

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
straight-line guess. `409 no_shared_plan` if the trip has no plan to go to yet. `409 trip_over` once the
trip is over, with or without a plan: nobody's position is asked for any more, so do not ask.

Each one is a route we pay for, so it has a limit of its own on top of that of the trip routes: 30/min
per member and 120/min per address. That is enough to ask again every 100 metres in a car, and no
client should ask more often. The answer is kept nowhere, not even for a minute: its line begins where the
person stands, and kept answers would be a trail of where they have been.

### `DELETE /v1/trips/{code}/plan` — needs `X-Trip-Token`
Takes the plan off the trip and returns it. The plan itself is not deleted anywhere else; this
only unshares it.

### `DELETE /v1/trips/{code}` — host only
Ends the trip early, deleting every member and position with it. `200 { "ended": true }`.

Everyone else finds out on their next request: once the trip is gone, a member holding a valid
pass for **that** code gets `410 trip_ended` instead of the usual `404`, and the clients say so
rather than letting the map quietly empty.

Nothing is stored to make that possible, which is the point — the rows really are deleted. The
pass itself is the evidence: it names the trip it was minted for (`cod`) and runs until the day the
trip was to be deleted, so a pass that still verifies while its trip is missing means that the trip went
before that day. Either the host ended it, or the host made it shorter, its 30 days have passed since, and
this device was not opened in between to be handed the shorter pass. The answer cannot tell which. So a
client says "The host ended this trip." only of a trip that was still going on (`endsAt` not reached), and
"This trip has ended." of one that was over.
Anyone without such a pass still gets the same `404` as for a code that never existed, so this
tells a stranger nothing.

One consequence worth knowing, because it looks like a bug and is not: a pass minted **before
`cod` existed** cannot be matched to the code being asked about, so its holder gets the generic
`404` rather than the notice. It corrects itself — every pass issued since carries `cod`, and the
old ones expire with the trips they were minted for — so this is a wrinkle with a deadline rather
than something to build machinery for.

## Saved plans

Up to December 2026 a day could be kept with an account. No client offers it, and no new ones are
taken: they held where the day started and had no end date. What was kept can still be read and
deleted, and goes with the account. Once the table is known to be empty, these endpoints can go.

### `POST /v1/plans/saved` → `410 saving_ended`

### `GET /v1/plans/saved` → `{ "plans": [ { "id": "…", "title": "…", "savedAt": "…", "plan": { … } } ] }`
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

`plan.startTime` (`HH:MM`, optional) is when the day sets off. Send it; it is **not kept**, because with the
time of the first stop it would say how far from there the sharer started. It only tells that the first stop
of a day that sets off at 23:55 is on the next morning: `date` then becomes that of the first stop, so that
the times of a link always climb from 00:00 of its `date`.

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

To tell whether the day is under way and which stop is next, ask `POST /v1/context` for the first
stop's `timeZone` and use the clock there; the link does not store a zone.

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
`POST /v1/session` 30/min · `POST /v1/venues/search`, `POST /v1/plans` and `POST /v1/plans/shared`
together 12/min · `POST /v1/plans` with `keepOrder: true` 40/min, counted apart · everything else
120/min. Trip routes are counted per member (60/min, and 900/min per address);
`GET /v1/trips/{code}/open` is one of them and, without a pass, counts per address.
`POST /v1/trips/{code}/me/route` also has 30/min per member and 120/min per address.
