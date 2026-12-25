# Odyssey: final design

Mockup: `mockup.html`. Open a state with `?state=NAME`:
`first, where, denied, which, idle, thinking, results, picked, place, second, again, planning, plan, plan-edit, tomorrow, empty, error, error-first, when, how, change, newday, lisbon, share, sent, signin, invite, dead, trip, trip-new, account, account-in`.
To see a failure, search for "lunch offline". To see "nothing found", search for "pottery class".
Where the mockup and this text differ, this text wins. Section 15 (after the review) wins over sections 1 to 13.

## 1. The idea in three sentences

1. A person makes a day in three visible steps, **Say it, Pick places, Your day**, and every screen has one glowing button (or one plain sentence) that says what to do next.
2. What a person picked belongs to them: a new search, a failure, a new time, Back or a changed mind never throws it away, and nothing old disappears before the new thing is there.
3. Settings are three cells that say what they are (**Where, When, How far**), each opens one short list, and one tap answers it and closes it.

Rules that decide every doubtful case:

- One glow per screen. If a second thing glows, one of them is wrong.
- No control exists twice on one screen. No fact is written twice in one row.
- Words come from the state. A label never claims something the server has not confirmed.
- The bottom bar holds only the next action (and, above it, one message with Undo). Everything else scrolls.
- A person never has to read a colour: amber always comes with words.

## 2. Frame

| Part | Phone upright (< 700 px wide) | Tablet, desktop, phone sideways (>= 700 px wide) |
| --- | --- | --- |
| Step bar | top, 52 px, over the map | top of the left column, 53 px (46 px sideways) |
| Panel | bottom sheet; a card under the step bar on Say, Where and Invite | left column: 410 px; 384 px from 700 to 1100 px; 432 px when the height is <= 520 px |
| Map | behind, the part above the sheet | right of the column |
| Choices (sheets) | bottom sheet over the page | centred dialog, max 440 px |
| Before a place is known | plain dark background, no map loaded | card in the middle, 520 px wide (640 sideways), no map loaded |

- Sheet heights on phones, share of the screen height: Pick 67% (69% when the height is <= 700), Day 67% (72%), Trip 62% (66%). "Nothing found" and "first search failed" are as high as their content, max 75%. The handle can be dragged or tapped (half and full); map 34%, max 230 px. A drag moves the sheet with the finger; a tap toggles. The handle row is 26 px high and lies inside the sheet, never over other buttons.
- Panels are `rgba(18,20,32,.93)`; the blur is decoration only. Map labels must not be readable through a panel (52).
- Nocturne tokens stay. Grey text is `#9397ab` or lighter, never `#75798c`. Smallest text 12 px. Smallest target 44 x 44 px, except links inside a sentence (they get 12 px padding above and below).
- Motion: 300 ms at most. With reduced motion: none, and the map jumps.

**Step bar.** `1 Say it`, `2 Pick places`, `3 Your day`, then `Menu`. The step you are in has a lit number and weight 500; a finished one has a tick. A step is a button when it can be opened: Say it always; Pick places when a search has found something; Your day when 2 or more places are picked, or a day exists. Otherwise it is plain text, not a dead button. In a trip the bar shows the trip's name instead, with `My day` as the way back when this person has a day of their own.

## 3. Screens: next action and exact words

`{n}` numbers, `{place}` "SoHo", `{words}` what the person typed. "place/places" and "stop/stops" follow the number.

### 3.1 Say it, first visit (no place known) - next: **Search**, or tap an idea

- Brand line: `Odyssey`. Heading: `What do you feel like doing?`
- `Say it in your own words. I'll show what's open nearby, you pick what you like, and I'll put it in order for your day.`
- Field, placeholder `Museums, lunch, a park`, button `Search` (glow). `Or tap one:` `Museums` `Food` `A bike ride` `Just explore` (each searches at once with exactly those words).
- `No account needed. Your searches aren't kept.` + link `Privacy`.
- Empty search: `Type a few words, or tap one of the ideas.` in amber under the field, focus back in the field.
- No location question, no map, no settings. This screen is in the HTML the server sends.

### 3.2 Say it, later (place known)

- Heading `What do you feel like doing?`; with picks: `What else do you feel like?` + `Your {n} places stay in your day.`
- Field: without picks it holds the last words, selected on focus; with picks it is empty.
- Then the three cells and one line of weather: `46°F and clear. Dark from 4:32 PM.` (left out when the server has none; hidden sideways).
- With a running trip, one strip on top of steps 1 to 3: `You're in a group trip: {name}` + `Open it` (section 15).

### 3.3 Where (only when no place is known and somebody asked for something) - next: **Use my location**

- `Back`. Heading `Where should I look?` Line: `I'll look for "{words}" around there.`
- `Use my location` (glow). Under it: `Your browser asks first. I use it to search. If you make a day, its start stays only in this browser.` (apps: `Your phone asks first. I use it to search. If you make a day, its start stays only on this phone.`)
- `Or type a place`, placeholder `City, area or address`, button `Look here`. As soon as something is typed the glow moves to `Look here`.
- While the device looks: `Finding you. If your browser asks, choose Allow.` + link `Type a place instead`. **No time limit runs while the permission question is open.** After permission is given: 12 s, then as "not found" below.
- If the site already has permission, this screen is skipped: the search starts and the place is found on the way.
- Blocked: heading `Type a place to look around`. `Your browser isn't sharing your location. That's fine: a place works just as well. I'll look for "{words}" there.` Field label `City, area or address`, placeholder `For example: Lisbon`, `Look here` glows and the field has the focus. Folded: `I'd rather share my location` -> `Tap the icon beside the web address, find Location and choose Allow. I'll notice and carry on by myself.` (iPhone: `Open Settings, choose Odyssey, then Location, then While Using the App.` + button `Open Settings`; Android: `Open Settings, choose Permissions, then Location.` + `Open Settings`.) The site listens to `navigator.permissions` `change`; the apps check when they come to the front.
- Device could not find a position (allowed, but no fix): same screen with `I couldn't find where you are. Type a place, or try again.` + link `Try again`.
- Typed place not found: `I can't find "{typed}". Check the spelling, or add the country.` Empty: `Type a city, an area or an address first.`
- Several matches: heading `Which "{typed}"?`, `There is more than one.`, one button per match with the region under it (`Springfield, Illinois` / `United States`), link `Type another place`. One match: no question.
- After an answer the search starts by itself. This screen is replaced in history: Back never returns to it once a place is known.

### 3.4 Pick places - next: add 2 places, then **Plan my day · {n} places**

From top to bottom, all of it scrolling:

1. Field with the words (selected on focus) and `Search` (no glow).
2. Three cells: `Where` / `{place}`, `When` / `Now, 12:40 PM` or `Tomorrow, 10 AM`, `How far` / `30 min walk`. The When value is amber when it is not Now.
3. `{n} places near {place}` (sideways: for screen readers only). When not Now: `Hours are for tomorrow, 10 AM.` When Now and the place is in another time zone: `It's 5:40 PM there now. Planning ahead?` + link `Choose a day`.
4. If places from other searches are picked: `{n} earlier places are in your day` (one: `{name} is in your day`) + `Show` / `Hide`. Show lists them as rows with a tick for a number.
5. The rows. Open ones first in the server's order, then later-opening, then closed.
6. `Something else too?` `Your places stay in your day.` + the ideas (not the one just searched).

**Row**: number (the same as on the pin), name with a small arrow (wraps, never cut), status, `{n} min walk · {kind}`, and `Add` / `Added`.

- Status: `Open until 6 PM` · `Closes soon, at 2 PM` (amber, 90 minutes or less) · `Opens at 6 PM, closes 11 PM` · `Closed since 5 PM` · `Closed today` / `Closed on Monday` · `Open 24 hours` · `Hours unknown`.
- Closed for the chosen day or time: no `Add` (unless it is already added); grey pin.
- Tap on the row opens it in place, on every size: description, `Known for: ...`, up to 3 `Try: {name} (praised in reviews)` or `(widely known)`, `★ 4.8 from 5,210 reviews · medium prices`, `{address} · 0.7 mi away`, then `Directions` and `Website`. Price level 1 to 4: `low prices`, `medium prices`, `high prices`, `very high prices`; 0 or none: nothing. No currency signs (54). `Add` of the open row glows; one row is open at a time; the row scrolls fully into view.
- `Added` tapped again takes the place out. No question, no message: the row and the bar show it.

**Bottom bar**

| Picks | Bar |
| --- | --- |
| 0 | `Add 2 or more places to plan your day.` with a small line of empty circles |
| 1 | `1 place added. Add 1 more to plan your day.` |
| 2 to 8, no day yet | **`Plan my day · {n} places`** |
| day exists, picks and settings unchanged | **`Back to my day`** |
| day exists, something changed | **`Update my day · {n} places`** (also with 1 place) |
| ninth tapped | message `A day holds 8 places. Take one out first.` |

The bar's button loses its glow while a row that is not added is open, or while `Try again` is on screen.

**Searching.** First search: `Looking near {place}` + `Finding places for "{words}", then checking their hours.`, three grey rows, bar `Stop`. With an older list: heading `Looking for "{words}"`, `Your {n} places stay. The old list stays until the new one is here.`, old rows dimmed and not tappable. After 6 s: `Still looking. This can take up to 20 seconds.` `Stop` = Back = the old list, untouched. Only the search line and the radar move.

**Nothing found**: `Nothing for "{words}" within a 30 min walk`, `It may be further away.` (+ ` Your {n} places are still in your day.`), bar **`Look within a 45 min walk`** (next row of the table in 3.6; after 60 min walk it is `20 min drive`; after 60 min drive no button and `Try other words above, or another place.`). Tapping it changes the How far cell and searches the same words.

**Failed**: with an older list, a box above the rows: `I couldn't look for "{words}"` + reason + **`Try again`**; the older list, picks and day stay usable, and the reason ends with `The places below are from "{old words}", and your {n} places are safe.` Without an older list: heading `I couldn't look for that`, reason, `Your words are still here.`, bar **`Try again`**. The box goes away when a search works or the person goes back.

Reasons: offline `You seem to be offline.` · timeout `It took too long.` · 429 `That was a lot of searches in a minute. You can try again in {s} seconds.` (button counts down) · anything else `Something went wrong on our side.` (`upstream_failed`, `server_error`). An answer without places is never an error: it is "nothing found".

### 3.5 Your day - next: **Directions to stop {n}** or **Share this day**

- Heading `Your day`. `Wed, Dec 23, 12:40 – 5:45 PM`. `4 stops, 1 h 5 min walking. 46°F, dark from 4:32 PM.` (weather today only).
- Two cells: `When`, `Getting around` (`On foot` / `By car`). The When cell says when this day starts, not what time it is: `Today, 3:25 PM`, `Tomorrow, 9 AM`, `Sat, Dec 26, 9 AM` (section 15).
- `Leave {place} at 12:40 PM`. If the server moved it later by more than 10 minutes: `No need to go sooner: it opens at 11 AM.`
- Between stops: `11 min walk, 0.5 mi` + `Directions` (previous stop to next stop). The leg that is the glowing button does not repeat it.
- Stop: number, name, `12:51 – 1:36 PM`, `45 min here, open until 5 PM`, `Change`. Warnings in amber: the server's sentence as sent, plus one link that fixes it: `Go here first` when the place closes before arrival and it is not stop 1, else `Remove it`.
- End: `Back in {place} at 5:45 PM`. Then `Add another place` (to step 2, last list).
- `Change` opens the stop: the note from the plan, `−` `Stay 1 h 15 min` `+` (15-minute steps, 15 min to 8 h), `Go earlier` `Go later` `Remove`; `Change` reads `Done`.
- Every change is applied at once. Message: `1 h 15 min at Tenement Stories House. Back at 6 PM.` + `Undo`; `{name} removed. Back at 4:39 PM.`; `{name} is now stop 2. Back at 5:50 PM.` Until the server has answered, the later times are dim and the message has no "Back at". If it fails: the old day comes back and the message is `That change didn't work. Your day is as it was.` + `Try again`.
- Removing the last stop: step 2, `{name} removed. Your day is empty.` + `Undo`.
- A day made for Now that has not been started 20 minutes after "Leave": one line under the cells, `This day was to start at 12:40 PM.` + link `Start from now`. The day never recalculates by itself.

**The glowing button**

| Situation | Button | `Share` at the top right |
| --- | --- | --- |
| touch screen, and leaving within 2 hours or already under way | `Directions to stop {n}` + the name | yes |
| computer, or another day, or leaving later than 2 h from now | `Share this day` | no (it would be there twice) |
| own trip runs and the day differs from what the group sees | `Send the new day to the group` | yes |
| last stop is over | `Directions back to {place}` | yes |

`{n}` = the first stop whose end is still to come, by the place's clock.

**Planning.** First time: `Putting your {n} places in order`, `Checking the way between them, and when they're open.`, the names, bar `Stop`. When a day exists: the old day stays, dimmed, with `Working out the new times. This is still the old day.`; `Stop` puts the setting back and says `Nothing changed.` Failure: old day (or the list) stays, `I couldn't plan your day.` + reason + `Try again`.

### 3.6 The choices behind the cells

- **When do you want to go?** `Now` · `This evening` (6 PM; from 5 PM on 8:30 PM; from 8 PM on not shown) · `Tomorrow morning` (10 AM) · `Another day or time` -> `Day`, `Time` (the system's own fields, 16 px, start at tomorrow 11 AM) and **`Use this time`**. In another time zone first: `Times are Lisbon time. It's 5:40 PM there now.` The first three apply and close with one tap. A time in the past on today: `That time has passed. Choose a later one.`
- **How far can it be?** `On foot` 15, 30, 45, 60 min · `By car` 10, 20, 40, 60 min; the distance small under it. One tap sets both distance and walk/drive, closes, and searches the same words once. Default 30 min on foot. Straight-line radius = minutes x 80 m (walk) or 833 m (car), divided by the detour 1.3: 900 / 1,850 / 2,800 / 3,700 m and 6.4 / 12.8 / 25.6 / 38.5 km.
- **How do you get around?** (on Your day) `On foot` `By car`. One tap, closes, new times.
- **Where should I look?** `Now: SoHo, New York. I'll look for "{words}" at the new place.` Then as 3.3, with `Use my location` only when the present place was typed.
- **Start a new day in {place}?** `{place} is far from the {n} places you picked in {old}. A day can only be in one area.` **`Start a new day in {place}`** / `Keep my day in {old}`.
- **Share this day** `A link shows the stops and times for 30 days. It never shows where you start.` **`Send a link`**, then a list: `Go together as a group` (`Everyone sees this day and, if they want, each other on the map.` + signed out: ` You sign in, they don't.`), `Save as PDF` (`To print, or to read without a signal.`). Phone: the system share menu opens; afterwards `Anyone with the link can see it until Jan 22.` Computer: `The link is copied`, `Paste it into a message. It works until Jan 22.`, the link in a field, **`Done`**.
- **Sign in to start the trip** `Only the person who starts a trip signs in. Your day stays right here.` `Sign in with Apple`, `Sign in with Google` (same size, Apple first, both always there; Android: Google only, section 15), `I keep your name and email for the account.`
- **What should we call the trip?** `Your friends see this name.` Field, filled with `A day out, {Dec 23}`, **`Start the trip`**.
- **Menu**: `Your group trips` (if any), `Your account` (`{name}, signed in with Apple`; `Sign out`, `Delete my account`) or `Sign in` (`Only needed to start a group trip.` + both buttons; Android: Google only), `Units and clock` (`Distance` Miles/Km, `Temperature` °F/°C, `Clock` 1:30 PM/13:30), `About Odyssey` (`How it works`, `Privacy`, `Cookies`, `Terms`).
- Delete account: `Delete your account?` `Your account and the trips you started are deleted at once, and you leave the trips you joined. This can't be undone.` `Keep my account` / `Delete it`.

Every sheet has an X, closes with Escape, Back or a tap outside, and gives the focus back to the button that opened it.

### 3.7 Group trip

**Invite** (`/t/{code}`, own page, no step bar) - next: **Join the trip**
`A friend invited you to a group trip` · `You'll see the plan for the day and where to meet the others. No account needed.` · `Your name, so the others know who joined` (filled in when signed in) · `Join the trip` · `Nobody sees where you are unless you turn that on inside.` Empty name: `Type a name first. A nickname is fine.` Trip full (`trip_full`): `This trip is full. Ask your friend to make room.` No trip name and no host name (not decided by the owner).
Dead or wrong link: `This invite doesn't work any more` · `The trip has ended, or part of the link is missing. Ask your friend to send it again.` · **`Plan a day of my own`**. Someone who already is in the trip goes straight in.

**Trip** - next: **Directions to the group**, or for a host who is alone **Send the invite**

- Alone: `Your trip is ready` · `Send the link to the people coming with you. They only type a name.`
- Card: `Next stop for everyone` · name · `The group is there 2:21 – 3:21 PM.` · with a position: `23 min walk for you.` + link `Go by car` / `Go on foot`. No plan: `No plan yet` · `It shows here by itself when someone adds one.` All stops over: `The day is done` and no button.
- Switch, always directly under the card, always on screen without scrolling (51):

| State | Title | Line | Switch |
| --- | --- | --- | --- |
| off | `Show me on the map` | `Off. The others see only your name.` | off |
| waiting for the first position | same | `Finding you. Nobody sees you yet.` | off, pulsing |
| on (the server's answer has my position) | `You're on the map` | `The others see you while this page is open.` (apps: `The others see you while Odyssey is open.`) | on |
| was on, no position reached the server for 5 minutes | `You're on the map` | `Paused: no signal. The others don't see you right now.` | on, pulsing |
| blocked | `Show me on the map` | `Off. Your browser is blocking your location. Allow it beside the web address, then switch this on again.` (apps: + `Open Settings`) | off |
| switching off failed | `You're still on the map` | `I couldn't take you off. Trying again.` | on |

- `{n} people` + `Show everyone` (when 2 or more are on the map). Each: `{name}` + `, started the trip` / ` (you)`, `On the map` / `Not on the map`, `Show` (zooms to them). `Invite more people`.
- `The day, Wed, Dec 23`: stops with `{time}, done` / `, next`. Tapping one makes it the card above.
- At the end, quiet: `Plan a day of my own` (guest) · `Take this day off the trip` (only for the host and the person in `setBy`; asks `Take the day off for everyone?` `Keep it` / `Take it off`) · `Leave the trip` / `End the trip for everyone`, asked once:
  - `Leave this trip?` `Your name and place on the map are deleted. You can join again with the same link.` `Stay` / `Leave the trip`
  - `End the trip for everyone?` `The link stops working, and everyone's place on the map is deleted. This can't be undone.` `Keep the trip` / `End it for everyone`
- Messages: `{name} joined the trip.` · `{setBy} changed the day.` · `The day was taken off the trip.` (the route and the glowing button go away with it, 15) · `The host ended this trip.` · `You left the trip. The same link lets you back in.` + `Join again` · `The trip has ended for everyone.`
- The invite code is shown nowhere (35).

### 3.8 Other pages

- **Shared day** `/p/{id}`: the Day screen without cells, `Change`, start and way back. Heading = its title. On the day itself on a phone the glow is `Directions to stop {n}`; else **`Plan a day of my own`**. Quiet: `Start a group trip with this day`. Dead: `This link doesn't work any more` · `Shared days are deleted after 30 days. Ask your friend to send it again.` · **`Plan a day of my own`**.
- **How it works, Privacy, Cookies, Terms**: four separate pages, each with a table of contents of its own headings and `Back to Odyssey`.
- **Unknown address**: Odyssey's own page. `This page doesn't exist` · `The address may be mistyped.` · **`Plan a day`**.

## 4. What every change does

| Change | Results | Picks | Day |
| --- | --- | --- | --- |
| New words | old list stays dimmed until the new one is there; then a new list, the old one is one Back away | kept | kept; bar says Back to / Update my day |
| Same words, same settings | nothing is sent; `These are the places for those words.` | kept | kept |
| Distance or walk/drive in How far | the same words searched once with the new distance; new list | kept, also outside the new distance | kept; if walk/drive changed: Update |
| Walk/drive on Your day | untouched | kept | new times at once, same order when the person set it; old day dimmed meanwhile |
| Date or time on Pick | **no search**: status and order of the same list are worked out again from the hours already there | kept, also if closed then (the row says so) | Update |
| Date or time on Your day | as above | kept | new times at once |
| Place, same area (<= 100 km from the nearest pick) | same words searched there | kept | Update |
| Place, far away, no picks | same words searched there | - | - |
| Place, far away, with picks | asks first (3.6). Yes: all lists, picks and the day go, then the search. No: nothing changes | as said | as said |
| Search fails or is stopped | older list back | kept | kept |
| Nothing found | list empty, older one is one Back away | kept | kept |
| Planning fails or is stopped | kept | kept | old day kept |
| Add / take out in the list | - | changed | Update |
| Remove / move / stay on Your day | tick follows | removed one goes | changed at once, Undo |
| Units, clock, temperature | relabelled | kept | relabelled, warnings asked again only when next planned |
| Clock moves on (Now) | status worked out each minute; order only when the list is opened again | kept | never by itself |
| Trip started, left or ended | kept | kept | kept |
| Reload | gone; the place and settings stay with the picks | kept in this browser (section 14) | kept in this browser (section 14); a trip comes back from its address |

## 5. Back

An entry is `{ run, screen, n, open, edit, sheet }`: names and small numbers only. **Never words, a place, a place id or a coordinate**; the address stays `/`. Open rows and stops are remembered in memory; the entry says only that one is open.

| You are at | Back goes to |
| --- | --- |
| a sheet | the screen under it |
| an open row or open stop | the same screen, closed |
| Your day | the list it was planned from |
| second list | first list, at its old scroll position, with its own words, place and distance in the cells |
| first list | Say it |
| Where | Say it |
| while searching or planning | stops it; the screen before |
| trip opened from the day | the day; the trip goes on |
| trip opened from an invite link | leaves the site; the trip goes on, the pass stays |
| Say it | leaves the site |

- Replaced, not added: Where once a place is known; widening and Try again; a search or plan started while a row is open (the closed row is what stays behind); sign-in, trip name and trip over the Share sheet.
- Step bar buttons add an entry. Escape = Back for sheets and open rows.
- `run` is a random number per page load. An entry of an earlier load has nothing to show, so it is skipped with one more `history.back()`.
- Measured in the mockup after two searches, a day, an open stop and an open sheet: 5 presses to Say it, the next one leaves. No screen comes twice.

## 6. Focus, screen readers, large text, sideways

- After each step the focus goes to the heading (`h1`, `tabindex=-1`), on a computer to the field on Say it. Opening a row, a stop or a sheet: focus on it; closing: back to its button. After Undo: to the changed stop.
- One polite live region: `Looking for museums near SoHo` · `8 places found. Pick the places you like.` · `Mercer Museum of Modern Design added. 2 places in your day.` · `Your day is ready. 4 stops, back at 5:45 PM.` · every message.
- Order in the page: step bar, field, cells, rows, bar, map. The map is one Tab stop; pins are reached with the arrow keys and carry `name, status`.
- **List and map** (37): pointing at a row lights the pin and the other way round; pressing a pin opens its row and scrolls to it. On a phone the number does the pointing; a pin that would cover a more important one becomes a dot that still opens its row.
- **Names on pins** (38): only from 1000 px, only where they fit inside the free part of the map and touch nothing; long ones end in `...` at 210 px. Order of importance: open row, picked, others, closed.
- The map fits start + open or picked places inside the free area. After a pan or zoom `Show all` appears; the map never moves by itself after that, except when a row or person is opened. No zoom buttons on phones.
- **Large text**: rem units; from 130% the three cells stand under each other (label left, value right); from 160% `Add` stands under the row's text, the step bar shows only `2 of 3: Pick places` with arrows, `Go earlier / Go later / Remove` stand under each other; from 200% the sheet is full height and the map is behind the handle. Nothing is cut with an ellipsis except pin names.
- **Sideways** (height <= 520): left column 432 px, heading and weather hidden, first idea row has 4 buttons, bar stays. Turning keeps screen, scroll row, open row and sheet.

## 7. Where the rest lives, and why

| Thing | Place | Why |
| --- | --- | --- |
| Distance | How far cell, minutes first | people know how long they want to walk |
| Date and time | When cell, on 2 and 3 | always readable, amber when not Now |
| Walk / drive | inside How far; own cell on Your day | one question instead of two; on the day the distance no longer matters |
| Weather, dark from | one line on Say it (later) and on Your day | only useful when deciding what and when |
| Units, clock | Menu | set once, by region at first |
| Group trip | Share this day; Menu when one exists | it is a way of sharing a day |
| Account | Menu; asked only when a trip starts | nobody needs it before |
| Legal | Menu, and Privacy under the first question | findable, not in the way |

**Taken out**: radius slider and dragging the ring, stat tiles, day bar with the hours, "New request" and "Clear", the detail card, the plan's headline, fixed cities, invite code, second "Directions" as main button, zoom buttons on phones, step texts that only pretend progress, legal texts inside the planner.

## 8. State machine

Written once, built three times: `web/app/lib/planner.ts`, OdysseyKit `PlannerModel.swift`, `android/core` `PlannerModel.kt`. Same names, same test names. Trips stay in `groupTrip.ts` / `TripModel`. No DOM, no views, no HTTP in it.

### State

```ts
type Screen = 'say' | 'where' | 'pick' | 'day'
type When   = { kind: 'now' } | { kind: 'at'; local: LocalTime }        // always the place's clock
type Reach  = { mode: 'walk' | 'drive'; minutes: number }               // one of the 8 values in 3.6
type Search = { id: number; words: string; place: NamedLocation; reach: Reach
                state: 'busy' | 'ok' | 'empty' | 'failed'; venues: Venue[]; error: ApiFailure | null }
type Basis  = { place: Coordinates; when: When; mode: TravelMode; ids: string[] /* sorted */ }
type Day    = { response: PlanResponse; basis: Basis; dwell: Record<string, number>; own: boolean }

screen: Screen
place: NamedLocation | null        placeSource: 'device' | 'typed'      zone: string | null
locating: 'no' | 'asking' | 'finding'                                   locationBlocked: boolean
choices: NamedLocation[] | null    placeError: { kind: 'empty'|'missing'|'noFix'; typed: string } | null
pendingWords: string | null        // said before a place was known
pendingPlace: NamedLocation | null // far place waiting for yes or no
when: When                         reach: Reach                         dayMode: TravelMode | null  // null = reach.mode
searches: Search[]  (last 5)       n: number (index of the one on screen, -1 none)
picks: Venue[]      (whole objects, in the order added, max 8)
openVenueId: string | null         editStopId: string | null
day: Day | null                    dayWork: 'none' | 'making' | 'measuring'   dayError: ApiFailure | null
message: { text: string; undo?: () => void; retry?: () => void; seconds: number | null } | null
```

Derived, never stored: `shown` (newest search at or before `n` with state ok), `canPlan` (picks >= 2, or a day exists and picks >= 1), `dayChanged` (`day.basis` differs from the basis now), `earlierPicks` (picks not in `shown.venues`), `nextStop`, `barKind`, `mainAction` (3.5), `statusOf(venue, date, minutes)`, `sortedVenues`.

`own` is true once the person has moved, added to or reordered a day by hand; then the order is kept in later requests as long as the set of places is the same.

### Ports

```ts
interface Trail { push(e: Entry): void; replace(e: Entry): void; back(): void }   // calls planner.show(entry)
```
Website: browser history. Apps: an array in the kit (`MemoryTrail`); Android's `BackHandler` and the iPhone's step bar and X call `back()`, which returns false when there is nothing to go back to.

### Events

| Event | Does | Keeps | Clears |
| --- | --- | --- | --- |
| `say(words)` | trims; empty: nothing. No place: `pendingWords`, permission known -> `useDevice()`, else screen `where`. Place: `search` | all | message |
| `search(words, {replace})` | same words, place and reach as `shown` and nothing busy: message only. Else cancels the running one, appends a busy search (drops anything after `n`), screen `pick` | picks, day, older searches | open row |
| search answers | only if its id is still the busy one: `ok` / `empty` / `failed` | everything | - |
| `stop()` | cancels the request, removes the busy search or plan, `trail.back()`; a stopped re-plan restores `when` and `dayMode` from `day.basis` | everything | busy |
| `widen()` | reach = next in the list, `search(words, replace)` | picks, day | the empty search |
| `retry()` | the failed request again, in place | all | the error |
| `useDevice()` | asks; `asking` has no deadline, `finding` 12 s. Fix: `setPlace` with the coordinates at once; the name comes later through `namePlace(id, name)`, which changes **only** the label | all | place error |
| `typePlace(text)` | 0 results `missing`, 1 `setPlace`, more `choices` | all | - |
| `setPlace(p)` | far from the nearest pick (> 100 km): `pendingPlace`. Else place = p, context asked for, then `pendingWords` or the words on screen are searched | picks, day | choices, place error |
| `startNewDay()` | picks, day, searches cleared, place = pendingPlace, words on screen searched there | when, reach | as said |
| `keepDay()` | pendingPlace = null | all | - |
| `setWhen(w)` | from Pick/Say: only re-derives. From Day: `makeDay()` | results, picks | open row |
| `setReach(r)` | saves it, `dayMode = null`, searches the words on screen once | picks, day | - |
| `setDayMode(m)` | `makeDay()` | results, picks | - |
| `togglePick(venue)` | adds or removes; ninth: message | all | - |
| `openRow(id)` / `openStop(id)` | same id again closes | all | the other open one |
| `openDay()` | day unchanged: show it. Else `makeDay()` and show screen `day` | all | - |
| `makeDay()` | `POST /v1/plans`; `keepOrder` when `own` and the same places; `dwellMinutes` only for stays the person set. Answer: day replaced. Failure: `dayError`, old day stays | results, picks, old day until the answer | - |
| `changeStay(id, ±15)`, `moveStop(id, ±1)`, `goFirst(id)`, `removeStop(id)` | draws the new order / stay at once from the known legs, `own = true`, `dayWork = measuring`, waits 500 ms for more taps, then `POST /v1/plans` with `keepOrder: true`. Answer: replaces it. Failure: back to the day before the first unsent tap, message with `retry` | results, day before for Undo | - |
| `undo()` | puts back day + picks from before, no request | all | message |
| `show(entry)` | from the trail: cancels work, sets screen, n, open; brings back the place and reach of that search (not `when`); missing data -> nearest earlier screen that has some | picks, day | message |
| `tick(now)` | clock texts; day of `now` older than 20 min -> `startLate = true` | all | - |

Rules: every request carries an id and an `AbortController` / cancelled `Task` / `Job`; a late answer is dropped. **No event clears results, picks or a day before the replacement is there.** Drawing locally may move a stop and dim times; it never invents times: only the server writes `arrive`, `depart`, `startTime`, `endTime`.

`statusOf`: windows for a date = the entry with that date in `hours.week`, else the weekday in `hours.usual`, else unknown; also yesterday's window when it ends after midnight.

### Test cases (same names in Vitest, XCTest, JUnit)

1. `aFirstRequestWaitsForThePlace` words kept, no request; after `setPlace` exactly one search.
2. `permissionAlreadyGivenSkipsWhere`
3. `theQuestionHasNoDeadline` 60 s while asking: still asking; allowed: 12 s, then `noFix`.
4. `aBlockedLocationLeavesOneAction`
5. `aLateNameChangesOnlyTheLabel` results, picks, day same objects.
6. `severalPlacesAreAsked`; `onePlaceIsNot`; choosing searches by itself.
7. `aSecondSearchKeepsPicksAndDay`; the old list is `shown` until the answer.
8. `aFailedSearchKeepsTheOldList` + retry works + error gone afterwards.
9. `aStoppedSearchLeavesNoTrace`
10. `sameWordsAskNothing`; same words with a new reach ask once.
11. `picksFromTwoSearchesArePlannedTogether` request holds the full stops of both.
12. `aNinthPickIsRefusedWithWords`
13. `aNewTimeSearchesNothing` 0 requests; status from `week`, `usual`, unknown; order changes.
14. `hoursAfterMidnightBelongToYesterday`; `daylightSavingNight`.
15. `thePlacesClockDecides` device New York, place Lisbon: Now is 5:40 PM there.
16. `wideningAsksOnceAndReplaces`; after 60 min walk comes 20 min drive; after 60 min drive nothing.
17. `aFarPlaceAsksFirst` yes clears, no changes nothing; 100 km is near, 101 km far; without picks no question.
18. `changedPicksMakeUpdate`; adding and removing the same place: `Back to my day` again.
19. `openingAChangedDayPlansFirst` a stale day is never shown as current.
20. `aFailedPlanKeepsTheOldDay`; `aStoppedReplanPutsTheSettingBack`.
21. `threeQuickTapsSendOnePlan` 500 ms; the last wins.
22. `aHandMadeOrderIsKept` through time and mode changes; adding a place gives the order back to the server and keeps the stays.
23. `undoAsksNothing` and restores day, picks and list ticks.
24. `aFailedChangeGoesBack`
25. `removingTheLastStopEmptiesTheDay` + undo.
26. `theDayNeverChangesByItself` tick 3 h: same response; `startLate` after 20 min.
27. `theNextStopFollowsTheClock` before, during, between, after, past midnight.
28. `backShowsTheListBefore` words, place, reach of that list; `when` unchanged.
29. `entriesHoldNoWordsAndNoPlace` every key an allowed name, every value a known name, boolean or small number.
30. `entriesOfAnEarlierLoadAreSkipped`
31. `anOpenRowLeavesOneEntry` row open -> search -> back: closed list.
32. `lateAnswersAreDropped` for search, plan, change, name, context.
33. Trips: `theSwitchFollowsTheServer` (all six states), `aRemovedPlanRemovesTheRoute`, `signOutForgetsPassesAndClosesTheTrip`, `aDeadInviteSaysSo`, `aMemberGoesStraightIn`, `leavingTheViewKeepsTheTrip`, `anEndedTripIsForgotten`.

## 9. API and contract changes

`docs/api-contract.md` first. All are additions; an old client keeps working. No new Places search and no new field in the Places field mask.

**A. `POST /v1/plans`: a day changed by hand** (needed for 6)

```json
{ "origin": { "lat": 40.7233, "lng": -74.0, "label": "SoHo, New York" },
  "localTime": "2026-12-23T12:40", "mode": "walk", "timeFormat": "12h",
  "keepOrder": true,
  "stops": [ { "id": "ChIJ…a", "name": "Mercer Museum of Modern Design", "kind": "Design museum",
               "lat": 40.7249, "lng": -73.9969, "dwellMinutes": 75,
               "hours": { "status": "open", "alwaysOpen": false, "today": [ { "open": "10:00", "close": "18:00" } ] } } ] }
```

- `keepOrder` *(optional, default false)*: the stops are visited in the order given; no model is asked. 1 to 8 stops (without it 2 to 8, as now).
- `stops[].dwellMinutes` *(optional, whole number, 15 to 480)*: the stay the person chose. It wins over the advice, also without `keepOrder`. With `keepOrder` and no value: the default for the kind of place; clients therefore send every stop's stay from the day on screen, and a stay that was cut is sent as it was intended.
- The answer has the same shape. With `keepOrder`: `meta.providers.llm` and `headline` are `null`, `orderedBy` is `"person"`, `note` is `""`: clients keep the notes they have, by `id`.
- `hours.today` is, as now, the windows of the planned date; clients take them from `hours.week` / `hours.usual`.
- Limit: with `keepOrder: true` its own bucket `plan-edit`, 40/min per IP; not the 12/min shared with searches.
- Cost: `DayPlanService` keeps each leg (from, to, mode) and each finished loop in `ResponseCache` for 15 minutes under hashed keys. A longer stay asks Google nothing; a move or removal asks for one loop.

**B. Hours for every day** (needed for 2, 3, 25), in each venue's `hours` of `POST /v1/venues/search`:

```json
"hours": { "status": "open", "statusText": "Open until 18:00", "alwaysOpen": false,
  "today": [ { "open": "10:00", "close": "18:00" } ],
  "week":  [ { "date": "2026-12-23", "windows": [ { "open": "10:00", "close": "18:00" } ] },
             { "date": "2026-12-24", "windows": [] } ],
  "usual": [ { "weekday": 1, "windows": [] }, { "weekday": 2, "windows": [ { "open": "10:00", "close": "18:00" } ] } ] }
```

`week`: 7 dates from the asked date on, holidays included. `usual`: 7 weekdays, 1 = Monday. Both `null` when unknown. The answer already holds the periods (`regularOpeningHours`, `currentOpeningHours`), so nothing new is bought. Remove "re-query when the date changes" from the contract. If a client gets no `week` (old server), it searches again on a new date and keeps picks and list meanwhile.

**C. Which Springfield?** (23): `POST /v1/locations/search` results get `"detail": "Illinois, United States"` (nullable), from the geocoder's answer.

**D. Is this invite alive?** (31): `GET /v1/trips/{code}/open`, session only, under the existing `trip` limiter (without a pass it counts per address, 60/min). `200 { "open": true }` or `404 trip_not_found`. No name, no host, no number of people. It tells no more than a join attempt does today.

**E. Meals at meal times** (no contract change): the model's advice per stop gets `meal: true|false`; `RouteOptimizer::cost` adds 45 minutes to a meal stop that starts outside 11:15 to 14:30 and 17:30 to 21:00 when another order can avoid it. The optimiser still decides. Two of the three mockups put lunch at 10 AM; real answers may do the same.

**F. Texts** (29, 53), no change of shape: `App\Domain\LegalContent` (sent by `GET /v1/legal`) and the bundled copy `web/app/lib/legalBundle.ts` drop "saved plans" and say that an account is deleted in the Menu. The website shows `about`, `privacy` and `disclaimer` + `attributions` (as Terms) on separate pages; Cookies has its own text on the website.

Server tests: `DayPlanTest` (keepOrder keeps it, asks no model, 1 stop, dwell respected and cut at closing, limiter apart, second call asks no matrix), `VenueSearchTest` (week with a holiday, usual, unknown, after midnight), `LocationsAndContextTest` (detail), `GroupTripTest` (open: true, ended, expired, unknown give the same 404, no names in the body), `RouteOptimizer` unit test (meal), `OctaneStateTest` unchanged and green.

## 10. Component by component

### Website (`web/app`)

| File | What |
| --- | --- |
| `lib/planner.ts` | rewrite to section 8. `runSearch`, `clearResults`, `clearPlan`, `setLocation` lose their clearing side effects; `pickedIds` -> `picks`; `plan` -> `day`; radius functions, `searchCenter`, `sheetHeight`, `steps`, `planSteps`, `aboutSection`, `exporting` go |
| `lib/trail.ts` **new** | `Entry` type, allowed values, `browserTrail(router)`, `memoryTrail()` for tests |
| `lib/reach.ts` **new** | the 8 values, metres, `next()`, reading an old saved radius as the nearest value |
| `lib/groupTrip.ts` | `signOut` clears all passes, `left` and the open trip; route dropped when `sharedPlan` is null; `sharing` from the server's member row; `paused`, `blocked`; `isOpen(code)`; account loaded before an invite is shown; ended trip forgotten |
| `lib/browserDeps.ts` | one `/v1/session` promise shared by all; permission query + `change`; deadline starts after permission; `reach` in `odyssey.prefs` (units, clock, reach only) |
| `lib/mapCamera.ts` | `fit(points, freeArea)`; free area from the panel's real rectangle |
| `lib/pinLabels.ts` **new** | which names fit, which pins become dots (pure, tested) |
| `lib/radar.ts`, `RadarOverlay.vue` | runs only while a search is busy; otherwise no animation frame is asked for |
| `utils/hours.ts` | `windowsOn(hours, date)`, `statusOf`, `sortVenues` |
| `utils/format.ts` | price words, reviews, `Now, 12:40 PM`, non-breaking space before AM/PM; euro signs go |
| `utils/time.ts` | dates and "this evening" on the place's clock |
| `components/PlannerScreen.vue` | frame only: step bar, panel, bar, layer, map slot |
| `components/StepBar.vue`, `SayScreen.vue`, `WhereForm.vue`, `PickScreen.vue`, `SettingCells.vue`, `PlaceRow.vue`, `BottomBar.vue`, `MessageStrip.vue`, `DayScreen.vue`, `DayStop.vue`, `ChoiceSheet.vue`, `WhenSheet.vue`, `ReachSheet.vue`, `NewDaySheet.vue`, `ShareSheet.vue`, `MenuSheet.vue`, `SignInButtons.vue`, `InviteScreen.vue`, `TripScreen.vue`, `SheetHandle.vue` | **new** |
| `GoogleMap.vue`, `MapCanvas.vue`, `PlaceholderMap.vue`, `StopPin.vue`, `UserPin.vue`, `MemberPin.vue` | change: loaded only once a place is known; dots, names by `pinLabels`; no ring dragging; clicks call `openRow` / `openStop` |
| `PlanLinkView.vue` | uses `DayStop` read-only |
| `AppleSignInButton.vue`, `GoogleSignInButton.vue`, `TravelGlyph.vue` | stay |
| delete | `AgentSteps, DesktopConsole, DetailCard, GroupTripDock, GroupTripPanel, LocationGate, LocationPill, MemberTripView, MobileChrome, NoticeToast, PickBox, PlanButton, PlanView, RadiusControl, ResultRow, StatTiles, TimeField, TimeSetter, TravelToggle, TripInviteStrip, UnitToggle, VenueFacts, AboutPanel, AboutRow` |
| `composables/useDismiss.ts` | becomes the focus trap + return of `ChoiceSheet` |
| `composables/useIsMobile.ts` | -> `useFrame()`: wide, sideways, touch |
| `pages/index.vue` | Say it from the server, the rest by step |
| `pages/t/[code].vue` | account and `isOpen` first, then Invite, Trip or the dead page |
| `pages/about, privacy, cookies, legal.vue` | own pages; `legal` shows Terms and keeps its address |
| `error.vue` **new** | the unknown-address page |
| `assets/css/odyssey.css` | tokens + shared parts only; the rest moves into the components |

The browser's history belongs to Vue Router, so the trail uses it: `router.push({ path: '/', force: true, state: { odyssey: entry } })` (`replace` alike) and reads `history.state?.odyssey` on `popstate`. Never call `history.pushState` with a bare object: it wipes the router's own fields.

Tests: `planner.test.ts` to section 8; component tests for each new screen (exact words, one `.glow`, focus); delete the tests of deleted components; one test that opens every screen and fails on two glows; Playwright-style walk of section 11.

### iPhone and iPad (`ios`)

| File | What |
| --- | --- |
| `OdysseyKit/PlannerModel.swift` | section 8; `Trail` + `MemoryTrail`; `daySelection` -> `picks: [Venue]`; `planBasis` -> `Day.basis`; `sheet` detents stay |
| `OdysseyKit/Reach.swift`, `PinLabels.swift` **new**; `HoursLogic, WallClock, Plan, MapCamera, TripModel, CoreLocationProvider` | as on the website; no deadline while the permission question is open (22) |
| `Views/RootView.swift` | frame: step bar, sheet (portrait) or column (`prefersSidebar`), map only when a place is known |
| `Views/StepBar, SayView, WhereView, PickView, SettingCells, PlaceRow, BottomBar, DayView, DayStopView, ChoiceSheets, ShareSheet, MenuView, InviteView, TripView.swift` **new** | one file each |
| delete | `BottomSheet, LocationGateView, RadiusControl, TimeSetterView, TopControls, ModeControls, VenueViews, PlanView, GroupTripView, MemberTripView`; reused parts (`AddressRow`, `GoogleSignInButton`, sheet drag) move |
| `PlanLinkView`, `LegalPanelView` | read-only Day; three separate texts |

- `.sheet` with `.presentationDetents` for the choices; the main sheet stays our own view over the map. Scrolling the list at half height first pulls the sheet to full.
- When: `DatePicker` compact. Share: `ShareLink`. Focus: `@AccessibilityFocusState` on headings; announcements through `AccessibilityNotification.Announcement`.
- Dynamic Type to AX5 with the breaks of section 6 (`ViewThatFits`, `@Environment(\.dynamicTypeSize)`). `AddressCopied` message in the normal colour.
- iPad: column 410 pt in both directions; Split View under 700 pt uses the phone frame. Sign in with Apple is the system button at the same height as Google's.

### Android (`android`)

| File | What |
| --- | --- |
| `core/PlannerModel.kt`, `Reach.kt`, `PinLabels.kt`, `Trail.kt`, `HoursLogic.kt`, `TripModel.kt` | twin of the kit, same commit, same test names |
| `ui/RootScreen.kt` | frame; column from 700 dp wide or when the height is <= 520 dp and the width >= 700 dp |
| `ui/StepBar, SayScreen, WhereScreen, PickScreen, SettingCells, PlaceRow, BottomBar, DayScreen, DayStop, ChoiceSheets, ShareSheet, MenuScreen, InviteScreen, TripScreen.kt` **new** | |
| delete | `BottomSheet, LocationGateView, RadiusControl, TimeSetterView, TopControls, ModeControls, VenueViews, PlanView, GroupTripView, MemberTripView.kt`; `ModelTextField, PlanLinkView, LegalPanelView, AppScope` stay |

- `BackHandler(enabled = trail.canGoBack) { model.back() }`; with predictive back only the top layer animates. The model already lives in `AppViewModel`, so turning keeps everything.
- `ModalBottomSheet` for the choices; Material `DatePicker` / `TimePicker` in the 12 or 24 hour clock of the Menu. Chrome Custom Tabs for legal links, `Intent.ACTION_SEND` for sharing.
- Font scale 2.0 with the breaks of section 6. TalkBack: `heading()`, `liveRegion = Polite`, `stateDescription` for Added.
- Sign in with Apple is not in the Android app (decided 23 December 2026, section 15).

### Design notes

`design/README.md`: replace the screen descriptions (glowing "Directions", three fixed cities, fixed sheet heights, 10 px labels are in it) with sections 2 and 3, and add: step bar, setting cells, row that opens, circle line, 100-ms rule for `Add` (it must react at once, no request behind it).

## 11. Speed

Order of what loads: question -> code of the question -> session -> (place known) map -> (first list) day code.

1. **First screen in the HTML** (44). `ssr: true` with route rules: `/`, `/t/**`, `/privacy`, `/cookies`, `/legal`, `/about` rendered by Nitro, `/p/**` and `/auth/**` in the browser. The rendered page holds no visitor data, so `/` may be cached for a minute in the server's memory; `NUXT_PUBLIC_*` stay runtime values. Stores start in `onMounted`; nothing visitor-specific may sit at module level, because a Node server answers many people with it. The form works before the code runs: a few lines inline keep typed words and a tapped idea, and the app takes them over. Critical CSS inline, the rest not blocking.
2. **Code split by screen** (47): static imports only for StepBar, SayScreen, planner, trail. `defineAsyncComponent` for PickScreen + map, DayScreen, sheets, trip, sign-in, legal texts. Pick's code is fetched when the field gets the focus or an idea is touched. The Google and Apple sign-in scripts load when the Share or Menu sheet opens.
3. **Compressed files** (47): `nitro.compressPublicAssets: { gzip: true, brotli: true }`; hashed files `immutable`, one year. Check on the live site that Cloudflare passes `br` through (not checked by anyone).
4. **Own font** (58): Inter variable, Latin + Latin-extended, one woff2 of about 70 KB in `public/fonts`, preloaded, `font-display: swap`, fallback with `size-adjust` so nothing jumps. The Google Fonts link and its preconnect go.
5. **Map only when a place is known** (46): the script tag is made when `place` is set; `preconnect` to the maps host when Where opens. Until the map is there the list is already usable.
6. **One session** (48): one promise in `browserDeps`, asked for right after the first paint, shared by planner and trips. It also wakes the API while the person types. The 429 and 401 paths renew it once.
7. **No waiting for names** (43): the search starts with the coordinates; the label shows `Near you` until the name is there, then only the text changes. If the API's first model step uses the place name in its cache key, send the label `null`.
8. **Nothing moves when nothing happens** (58): radar, timers and position watch stop with a hidden page, and the radar outside a search.
9. **Fewer requests**: date and time 0 (was 1 search each), same words 0, Back 0, walk/drive + distance 1 (was 2), a longer stay 1 small one without a model.
10. **Progress** (42): honest texts, `Stop` everywhere, old content stays. Real progress needs a streamed answer: later, not in this plan.

Budget, to be measured with the slow-phone profile of the audit before and after: question visible within 1.2 s (2.5 now), first screen code <= 70 KB compressed (about 176 KB of files now), 0 bytes from Google before a place is known, layout shift 0, radar 0% CPU when idle. These are targets, not measurements.

**Build order** (each step can ship alone; contract before clients, kit and core together)

1. Quick, no redesign: sign-out clears passes, own font, compression, one session, map after the place, radar still, legal pages apart, error page, price words. (17, 46, 47, 48, 53, 54, 56, 58)
2. Contract + API: B, A, C, D, E. (6, 23, 31)
3. State machine on the website with its tests, old components fed by it. (2, 3, 24, 43)
4. The same in OdysseyKit and `android/core`, one pull request.
5. Website: frame, Say it, Where, Pick, sheets, trail. (1, 7, 8, 9, 11, 18, 19, 21, 25, 26, 37, 38, 41, 49 to 52)
6. Website: Your day, share. (4, 5, 10, 20, 27, 28)
7. Website: invite, trip, menu, account. (12 to 16, 29, 32 to 36, 51, 55)
8. iPhone screens, then Android screens, in the order 5, 6, 7. (22, 39, 40, 57)
9. First screen from the server, code split, measure against the budget. (44, 47)
10. `design/README.md`, texts, store screenshots.

Acceptance: the seven tasks below on 390x844, 360x640, 844x390, 1440x900, by hand and as a script, with a screen reader once per platform.

| Task | Taps in the mockup (phone) |
| --- | --- |
| a. two museums and lunch from two searches, tomorrow, on foot | 10 |
| b. drop one, stay longer, link sent, directions to stop 1 | 7 to the sent link, 8 with directions (+1 in the phone's share menu) |
| c. blocked, Lisbon from home, first list | 4 + typing |
| d. invite to being on the map | 3 + a name (one is the browser's question) |
| e. nothing found, wider | 1 |
| f. turned sideways in the middle | 0 lost, bar still there |
| g. Back from a sheet over an open stop | 5 to the question, then leaves |

## 12. For the owner to decide

| Question | Default built here |
| --- | --- |
| 1. May a reload keep the day? | **Decided: yes**, in the browser itself, see section 14 |
| 2. May the radar stand still when nothing is searched? | **Yes** |
| 3. Account deletion on the website, saved plans | **Add deletion** (the API has it); **remove "saved plans"** from the texts, no client has them |
| 4. Trip or host name on the invite | **Not shown**; the page has room for one line if you allow it |
| 5. Who may take a day off a trip | the button is shown **only to the host and to who added it**; the server still allows everyone until you decide |
| 6. Cloudflare's bot script and cookie | not touched. Until then the cookie page must say that Cloudflare may set a security cookie |
| 7. One server always awake | **not assumed**; the early session request hides part of the wait |
| 8. A place more than 100 km away starts a new day after a question | **Yes** |
| 9. Meals are planned at meal times when possible | **Yes** |
| 10. Dragging the ring and free distances go away | **Yes**, eight choices instead |

## 13. All 58 problems

| No. | Result | By what, or why not |
| --- | --- | --- |
| 1 | solved, reload left | section 5; a reload still empties the day (question 1) |
| 2 | solved | picks and day outlive searches; section 4 |
| 3 | solved | place's clock (`timeZone` is in the contract), "It's 5:40 PM there now" |
| 4 | solved | `arrive` shown as sent, no sum in the client |
| 5 | solved | server cuts the stay; amber sentence + one fixing link |
| 6 | solved | Change: stay, earlier, later, remove; `keepOrder` |
| 7 | solved | bottom bar says it in words, `Add` instead of a circle |
| 8 | solved | bar pinned in the left column sideways |
| 9 | solved | system fields, 16 px, readable cell |
| 10 | solved | directions, share, group, PDF |
| 11 | solved | question first, location after the first request |
| 12 | solved | invite has its own page |
| 13 | solved | blocked state with words |
| 14 | solved | six states from the server's answer |
| 15 | solved | route and button go with the plan |
| 16 | partly | after a reload the host sees the group's day with times, next stop and directions, like guests. Changing that old day is left: the stored plan has no opening hours and no start, on purpose |
| 17 | solved | sign-out clears passes and closes the trip |
| 18 | solved | one field, four ideas |
| 19 | solved | row opens in place, everything once |
| 20 | solved | map fits the route in the free area |
| 21 | solved | typed place is the glowing action; no fixed cities |
| 22 | solved | no deadline while the question is open |
| 23 | partly | several matches are asked, the search runs by itself; suggestions while typing left: they cost money |
| 24 | solved | error belongs to its search, `Try again` |
| 25 | solved | labelled cell, amber, words |
| 26 | solved | the button names the next distance |
| 27 | solved | never shown out of date; bar says Update |
| 28 | solved | server leaves later (in the contract), one line says why |
| 29 | partly | deletion on the site, "saved plans" out, account named in Menu; the cookie sentence waits for question 6 |
| 30 | left | needs question 4; the page says "a friend" and what a trip is |
| 31 | solved | D, dead-invite page |
| 32 | solved | `My day`, Back leaves the view only |
| 33 | partly | button only for host and who added it, message to all; who took it off is not known, and the server rule waits for question 5 |
| 34 | solved | Show, Show everyone, "Not on the map" |
| 35 | solved | code gone |
| 36 | solved | account loaded before the invite, name filled in, ended trips forgotten |
| 37 | solved | both ways, scrolls |
| 38 | solved | names only where they fit, dots; to be tested on the real Google map |
| 39 | solved | no header row; cells that wrap |
| 40 | solved in the design | breaks in section 6; not tried on a device |
| 41 | solved in the design | section 6; not tried with a screen reader |
| 42 | partly | Stop, old content stays, honest text; real progress needs a streamed answer |
| 43 | solved | section 11.7 |
| 44 | solved in the design | section 11.1; to be measured |
| 45 | left | Cloudflare setting, question 6 |
| 46 | solved | no map before a place |
| 47 | solved in the design | split and compressed; to be measured |
| 48 | partly | one session, asked early; waking up stays (question 7) |
| 49 | solved | status, minutes, kind in full |
| 50 | solved | real handle inside the sheet |
| 51 | solved | switch is second on the trip screen |
| 52 | solved | denser panels |
| 53 | solved | own pages; shortening the legal text itself is not design work |
| 54 | solved | price words, "from 5,210 reviews" |
| 55 | solved | name asked once, filled in |
| 56 | solved | own error page |
| 57 | solved | normal colour; the location line is on the Where screen |
| 58 | solved | own font, radar only while searching |

## 14. The day stays in this browser, or on this phone (owner's decision, 23 December 2026)

"Let's ensure we amend our policy and actually store the trip locally in browser, so reloading does not lose it." This section wins over everything above that says otherwise. The iPhone and Android apps do the same by the same rules (decided the same day: "keep it on the phone too, same rules"): closing the app, or the system closing it in the background, does not lose the day.

- **What is kept**, in `localStorage` under `odyssey.day` with a version number: `picks`, `day` (answer, basis, stays, own), `place` with its source and zone, `when`, `reach`, `dayMode`, and when it was last changed. **Never kept**: the words of a search, result lists, messages, or anybody's position in a group trip. It is never sent anywhere by being kept; planning sends what it always sent.
- **State machine**: a port `DayStore { load(): StoredDay | null; save(day): void; clear(): void }`, used by the planner after every change to picks, day, place, when, reach or dayMode (not while a request is running: only confirmed days are kept). Stored data is untrusted: check its shape, ignore and remove what does not fit.
- **Opening the site again**: with a day, the person is on `Your day`; with picks only, on `Say it` with `Your {n} places stay in your day.` No location question, no search and no plan request happens because of a reload; weather may be asked for again. The first question must not flash up before the day appears. Back from a restored day goes to `Say it`, the next one leaves. History entries still hold no words, places or coordinates.
- **On the phone**: one file in the app's private storage, never part of a backup and never synced: iPhone, Application Support with complete file protection and `isExcludedFromBackup`; Android, `noBackupFilesDir`. The words are `Kept on this phone until {Dec 24}.` (`iPad` on an iPad, `tablet` on an Android tablet) + `Clear my day`, and under `Sign out` `This also clears the day kept on this phone.` Where this section says browser, tab or reload, read phone and opening the app again.
- **How long**: until the end of the day after the date it is for, by the place's clock, and never longer than 30 days after the last change. Then it is removed when the site is next opened.
- **Clearing it**: the last line of `Your day` is `Kept in this browser until {Dec 24}.` + link `Clear my day`. In the Menu, when there are picks or a day: the same line and link. It clears at once, goes to `Say it`, and says `Your day is cleared.` + `Undo`.
- **Shared computers**: signing out and deleting the account also clear it, in every open tab (`storage` event). When there is something to clear, the line under `Sign out` says `This also clears the day kept in this browser.`
- **Without storage** (private window, full, switched off): everything works as before and the "Kept in this browser" line is not shown.
- `No account needed. Your searches aren't kept.` on the first screen stays, because it is still true.
- **Texts** (about, privacy, cookies, in `LegalContent` and every bundled copy): say in plain words that Odyssey's servers keep nothing when you plan without an account, and that your picked places, the finished day and where it starts, which can be where you are, stay in your own browser or on your own phone so that a reload or closing the app does not lose them, for how long, and how to clear them. The cookies page lists it with the other things kept on the device. "Nothing stored" sentences that this makes untrue are corrected.
- **Tests** (the same names in all three): `aReloadKeepsPicksAndDay`, `aReloadAsksForNothing`, `aRestoredDayGoesBackToSayIt`, `aStoredDayIsForgottenTheDayAfter`, `clearingTheDayCanBeUndone`, `signingOutClearsTheStoredDay`, `theStoreHoldsNoWordsAndNoLists`, `aBrokenStoredDayIsIgnored`, `withoutStorageEverythingWorks`.

## 15. After the review (23 December 2026)

Six reviewers used the finished build. What they found changes these rules. This section wins over sections 1 to 13; section 14 stays as it is, except where it is named here. "Phone" stands for the word of the device, as everywhere.

### Shared by all three (same rule, same words, same test names)

| Where | Rule and exact words | Tests |
| --- | --- | --- |
| Where (3.3) | Under `Use my location`: `Your browser asks first. I use it to search. If you make a day, its start stays only in this browser.` Apps: `Your phone asks first. I use it to search. If you make a day, its start stays only on this phone.` The old sentence said that it is not kept, which section 14 made untrue. | - |
| Where, opened again | `Use my location` is offered whenever the present position is not known, also when the kept place once came from the device. Asked for a search from "where I am" after opening again: when the location is allowed already, the position is read once (at most 5 s) and the 500 m rule decides. Opening again still asks for nothing. | `afterAReloadTheLocationCanBeUsedAgain`, `theFirstSearchAfterAReloadLooksWhereThePersonIs` |
| When cell on Your day (3.5) | It says when this day starts: `Today, 3:25 PM`, `Tomorrow, 9 AM`, `Sat, Dec 26, 9 AM`, `Yesterday, 12:10 PM`. Only while another time has been chosen and is not worked out yet does it show that time. `Start from now` stays as it is. | `theDayCellSaysWhenTheDayStarts` |
| A day whose date has passed | Once its date has passed and one would be back (`endTime`). Line: `This day was yesterday.` + link `Start from now`. Main button **`Plan a new day`** (clears the day as `Clear my day` does, with `Undo`). | `yesterdaysDayOffersANewOne` |
| A day that is over for good (section 14) | It is also removed when somebody comes back to Odyssey that was never closed, not only when it is opened anew. | `aDayThatIsOverGoesWhenSomebodyComesBack` |
| List, everything closed | When no row can be added (and fewer than 2 places are picked): the line under the heading is `These places are closed now.` (another time: `Hours are for ... These places are closed then.`) + `Choose a day`, and the bar is one glowing button: `See what's open tomorrow, 10 AM`. It names the first of the 6 days after the one the hours are for, at 10 AM, on which something in the list can be visited (2 places if there are, else 1), sets When and orders the list again. No search. It is not there once there is a day. If there is no such day: `Choose another day, or try other words.` | `whenEverythingIsClosedTheBarGoesToAnotherDay` |
| List, most closed | At least half of the rows closed, for Now: `Most of these are closed now. Planning ahead?` + `Choose a day`, in every time zone. | `whenMostIsClosedAnotherDayIsOffered` |
| List, picks closed then | Above the rows, and above the line about earlier places (point 4 of 3.4), amber: `2 of your 3 places are closed then.` (one: `{name} is closed then.`; all: `Your 3 places are closed then.`; for Now `now`) + link `Choose another time`. | `closedPicksAreSaidBeforePlanning` |
| Your day, every stop closed | The fix of each warning is `Choose another time` (opens When) instead of `Remove it`. Closed is a stop that is shut on arrival and one that has not opened yet by then (`nothingOpen` counts `closed` and `later`). | `aDayOfClosedPlacesOffersAnotherTime` |
| Your day, a visit cut short | When the place is open on arrival and only closes early, there is no fixing link. An open stop never shows `Remove it` beside `Remove`. | `aShortenedVisitOffersNoFix` |
| A day under way | A new day from now (added place, `Update my day`, walk/drive, `Start from now` not included) leaves out the stops whose end has passed, unless nothing would be left. Message: `{name} is done, so I left it out.` (several: `2 stops are done, so I left them out.`) + `Put it back` / `Put them back`, which plans with them again. After `10 AM has passed, so this is for now.` it is one message. The new day is under way as the old one was. A stop that is over reads `{time}, done`. A day for now that nobody has started (20 minutes after "Leave") has no stops that are done. | `aDayUnderWayGoesOnFromHere`, `aStopThatWasLeftOutCanBePutBack` |
| A time that has passed | A chosen time more than 20 minutes ago becomes Now at the next search or plan, also on the same date, and it is said: `10 AM has passed, so this is for now.` | `aTimeThatHasPassedBecomesNow` |
| A sheet or an open row while something is under way | Opening and closing it (X, Escape or Back) neither stops the search or plan nor leaves its screen; `Stop` and Back afterwards do what they always do. | `aSheetOverASearchChangesNothing`, `aSheetOverAPlanChangesNothing` |
| `Stop` while a first day is planned | `Stopped. Your 2 places are still here.` | `aStoppedPlanSaysSo` |
| The day with another time or walk/drive fails | The setting goes back as with `Stop`, the old day stays with all its buttons, and the message is `That change didn't work. {reason} Your day is as it was.` + `Try again`. `Start from now` too. (When the places had changed as well, the day is still not the one asked for: then the box with `I couldn't plan your day.` as before.) | `aFailedNewTimePutsTheSettingBack` |
| Start a new day in {place}? | `{place} is far from the {n} places you picked in {old}. A day can only be in one area, so a new day there removes your {n} places.` (with a day: `... removes your {n} places and your day in {old}.`) Afterwards: `New day in {place}.` + `Undo`. | `aNewDayElsewhereCanBeUndone` |
| Say it, with 2 or more places | The bar of step 2 stands here too: `Plan my day · {n} places`, `Back to my day` or `Update my day · {n} places`. It glows until somebody types; then `Search` does. `Your {n} places stay in your day.` + `Show` / `Hide` lists them, to be taken out or put back. | `theFirstStepCanPlanWhatIsPicked` |
| Taking out a place that is not in the list on screen | `{name} taken out.` + `Undo`. The ninth-place message gets the link `Show my places` when there are earlier ones. | `anEarlierPlaceCanBePutBack` |
| A place with an unusable web address, or none | Only the link is dropped, never the place or the kept day. `googleMapsUrl` may be null. | `everythingThatWasKeptCanBeOpenedAgain` |
| A change by hand not yet answered | Kept with the day, and worked out when Odyssey is opened again. The only request opening again may cause. | `aChangeUnderWayIsKept` |
| Title of a sent day | `A day out, Dec 24`: for the link, for the group and as the name a trip starts with. Never the place the day starts from. | `theTitleDoesNotSayWhereTheDayStarts` |
| Directions links | The start is left out of the link when it is where the device is; Google Maps then starts from there. | `directionsKeepTheDevicesPositionOut` |
| A group trip | The strip reads `You're in a group trip: {name}` + `Open it`, for host and guests, also after opening Odyssey again, until the trip is left or over (section 16); without a last day also until its day has passed. The device remembers the code, the name and the end (`endsAt`) of the trip last opened, next to its pass. The Menu lists it too. A host's kept day belongs to that trip (`Send the new day to the group`), and Share offers `Open your group trip` instead of `Go together as a group`. | `aTripIsFoundAgainAfterAReload`, `aTripWhoseDayHasPassedIsNotRunning` |
| The switch, after opening again | While the others still see an older position and nothing is sent from here: `Show me on the map` · `Off since this page was loaded again. The others see your last place until 4:26 PM.` (apps: `Off since Odyssey was closed. ...`), switch off. Opening again never starts sharing. | `anOldPositionIsNotOn` |
| Passes of trips that are deleted | Removed at every start, once the trip's `expiresAt` has passed. A trip that is only over keeps its pass: the Menu still opens it (section 16). | `passesOfTripsThatAreOverGo` |
| Two trips opened quickly | Only the answer for the one opened last counts. | `onlyTheTripOpenedLastCounts` |
| Delete my account | `Your account and the trips you started are deleted at once, and you leave the trips you joined. This can't be undone.` The passes this device holds go along with the deletion, so the server takes the person out of everything in one step, and nothing is left to leave afterwards. `sign_in_required`, sent with a sign-in, means that an earlier try got through and its answer was lost: the account is gone, with the same clean-up (passes, trips, kept day, session) and the same `Your account is deleted.` Any other failure, a sign-in that has run out included, keeps everything as it was: `Your account is still there. {reason}` | `deletingTheAccountLeavesEveryTrip`, `aLostAnswerToTheDeletionIsADeletion`, `aFailedDeletionKeepsEverything` |
| Messages about the own day | Shown on the three steps only, not over a sent day or a group trip. | `aMessageAboutTheDayStaysOnTheSteps` |
| Two presses on the bottom button | After a press on it, the button ignores another one for 0.7 s once it has become a different one, so that a double tap on `Plan my day` does not press `Stop`. Only a press on the button itself starts this: after `Add`, `Update my day` hears at once. | - |
| A request cut off while the app was away | A phone cuts the connections of an app, or of a page, that is not on screen. A search or plan that ended like that is asked once more, by itself, as soon as Odyssey is back (on the website: when the page comes back on screen), and nothing is said. Only when that fails too is it a failure. | - |
| When a group trip is over | Section 16: at one moment for everybody (`endsAt`, worked out by the server) every client stops sending by itself. A trip is not over because one of its days is. | those of section 16 |
| Times of a day | They climb from the time the day sets off (`startTime`; 0:00 without one), wherever they are used: next stop, done, day over, rows, warnings, links, trips. Set off 11:55 PM, first stop 12:05 AM: that stop is next at 11:55 PM, and the day is not over at 12:10 AM. | `aDayThatSetsOffBeforeMidnightIsReadRight` |
| Signing out | Takes this person off the map first, of every trip they may still be shown in, also one that is only remembered: with its kept pass, before that is forgotten, and whatever the switch says. | `signingOutTakesTheLastPositionOffTheMap` |
| A chosen time in a place whose clock is not known yet | It is never judged by another clock. The zone is waited for as long as for "now"; if it stays unknown, the time stays as chosen and nothing is said about it having passed. | `aChosenTimeIsNotJudgedByTheWrongClock` |
| Hours of a place that goes on past midnight | `Open 24 hours` only when it is open around the clock on every date known. Otherwise `Open until 2 AM`, or `Open past midnight` when it is not known until when. | `openPastMidnightIsNotOpen24Hours` |
| `Clear my day` in the Menu | Works whenever it is offered, also during the first search for a new day: the kept day goes, and `Your day is cleared.` is said. | `clearingWorksDuringASearch` |
| Taking out the last place outside Your day | The old day goes with it, and `Undo` brings back both. A new place somewhere else never says `Update my day · 1 place`. | `theLastPlaceTakesTheOldDayWithIt` |
| The way to the group | Asked for only while the trip's screen is open. | `theWayIsAskedForOnTheTripScreenOnly` |
| The switch, pressed again and again | However slow the connection: when it ends off, the position is off the server. When the server says that the person is not in the trip any more, nothing is tried again and the trip is shown as gone. | `offAtTheEndIsOffOnTheServer` |
| `10 AM has passed, so this is for now.` | Joined only to a message about the person's own day, never to one about the group. | `aPassedTimeIsNotSaidAboutTheGroup` |
| The account after a start without a connection | Loaded when Odyssey comes back on screen or the Menu opens. `Sign out` is there whenever a sign-in is held. | `theAccountIsLoadedWhenOdysseyComesBack` |
| Distances | Rounded first, then the unit is chosen: 996 m is `1 km`. | in the format tests |
| Texts (about, privacy, cookies, terms) | They carry `updated`, the date they last changed. A stored or received copy that is older than the one built in is not used. | `anOlderCopyOfTheTextsIsNotUsed` |
| Line under the title of a sent day | `Thu, Dec 24, 10 AM – 12:30 PM`, and under it `2 stops, on foot.` It goes on being today's day until its last stop is over, also after midnight. | - |
| One glow | The halo belongs to the one next button. The current step and the numbers of the stops have the accent as a line, no halo. | the glow test counts halos |

`warningFix` is `goFirst`, `anotherTime`, `remove` or null. `barKind` has one more value, `anotherDay`. `mainAction` has one more kind, `newDay`. `SwitchState` has one more value, `old`.

### The server (the same for all three; exact rules in `docs/api-contract.md`)

- **Two meals** want 3 hours between them. Each minute less counts as a minute on the road, so lunch and dinner are not put straight after each other while another order can avoid it. Never at the price of a closed door: a short visit is better than a place that is closed on arrival, whatever the meals.
- **Nobody waits for hours outside an open place.** When the first opening that fits half of the stay is over an hour later than one that fits less, the visit starts at the earlier one and is shorter, if at least 15 minutes (the shortest stay there is) are left in it.
- **Warnings**: nothing is said about up to 10 minutes less, when that is no more than a quarter of the stay. An hour or more reads `4 h 26 min`.
- **`Open 24 hours`** is only true of a place that is open around the clock on all 7 dates. A closed holiday always wins, in the answer and in the clients. `Open until 24:00` is only true where the next date does not begin open.
- **PDF**: white, to be printed. It speaks as the Day screen does: `Wed, Dec 23`, `Leave SoHo at 12:40 PM`, `Back in SoHo at 5:45 PM`. The way to a stop stays on the page of that stop. Signs its font does not have are left out everywhere, also in the headline, the notes and what to try, and a very long word is broken instead of running off the page.
- **Texts**: they carry `updated`, and are asked for again each time (`no-cache`).
- **Saved plans**: no new ones are taken (410).
- **Group trips**: the day of a trip also keeps `startTime`, so that a day that sets off shortly before midnight is read right. Deleting the account takes the person out of every trip they joined, also of those joined before signing in, when the client sends their passes along. The way to the group has a limit of its own, and is never kept: it begins where the person stands.

### Android

Sign in with Apple is not in the Android app (decided the same day). It shows `Sign in with Google` only. Under it, in the Menu and in `Sign in to start the trip`: `Signed up with Apple? Use the website for those trips.` This replaces "Apple first, both always there" in 3.6 and 3.7 and the last line about Android in section 10, for Android only.

### Website only

- Words typed on `Say it` stay in memory while the tab is open. A newly planned day opens at its top.
- Another tab: when the day is cleared or changed there, this tab follows, unless something is under way here.
- In a small window (narrower than 700 px and up to 400 px high, which is what a page enlarged to twice its size gives), the step bar, the panel and the bottom button scroll away together.
- The pins of what is picked can be pressed on `Say it`: the place opens in the list behind `Show`.
- `/p/{id}` ignores what a mail program has taken into the link after the id.
- With Windows high contrast, the switch and the chosen options have borders.

### Known and accepted

- App 0.1.0 (TestFlight only) shows privacy texts that name buttons it does not have, until the new version, which is built from the same merge, is installed.

## 16. When a group trip is over (owner's decision, 24 December 2026)

"The trip sharing of location should stop the moment the trip is over. The trip could be a multi-day trip with people coming from different places or even countries." This section wins over everything above. A trip is **not** over when the day it shows is over: tomorrow the group goes on.

**A trip has a last day.**

- The sheet that starts a trip asks for the name and, below it, `Last day`: any date from that of the day being sent (today, if that day is over) up to a year (365 days) ahead. The first one is filled in, so an outing of one day needs nothing more. Under it: `Going for several days? Choose the last one. After it, nobody is shown on the map.`
- On the trip's screen everyone reads `Last day: Mon, Dec 28`: the date as the server sends it (`lastDay`), the same in every country. The host has `Change` beside it, also once the trip is over (same field and dates, `Save`).
- A day sent with a later date moves the last day there, at most a year ahead. It never makes a trip shorter.
- When the last day moves, everyone reads `The last day is now Mon, Dec 28.` After a new day, `{name} added a new day.` stands before it, in one message.

**The moment it is over is one moment for everybody**, wherever they or their phones are: the end of the last day (24:00) by the clock at the place, or, when the day shared for that date goes on past midnight, the end of its last stop. The server works it out anew whenever the day or the last day changes, and sends it as an instant (`endsAt`).

- The clock at the place is that of the day sent last, also after that day was taken off. A clock that is not known never replaces one that is: clients send the day's time zone, else the trip's, else the device's. The server reads a day without one (older apps) by the trip's clock; a day without a date changes neither the last day nor the clock.
- Whoever starts a trip or sends a day while the clock at the place is still being asked for waits for it, at most 3 s; the button says that it is busy. An answer about the clock that failed or is empty is never kept, and asked for again the next time.
- A phone's clock may be wrong: every answer carries the server's time (`now`), and clients measure `endsAt` against it. Which date is today for the last day is asked on the trip's clock (`timeZone`).
- The answer to a question asked before the end, or before Odyssey went to sleep, changes neither the end, nor the server's time, nor the pins.
- When the clock there differs from the device's, one quiet line stands under the card: `These are the times there. It's 11 PM there now.`

**At that moment**

- The server takes no more positions and works out no more ways to the group (`409 trip_over`), and shows nobody. It erases the positions within a few minutes (it does not sleep before the last one is gone; if that fails, it is woken every hour), and always before the trip can go on again.
- Each client takes everyone off its map and stops sending by itself, on any screen, with or without a signal. `trip_over` tells it the same and is no error. Whoever was on the map reads once, outside the trip's screen: `The trip is over, so you're off the map.`
- An app that was asleep asks for the trip first and judges by that answer. Until then it sends no position and asks for no way.
  - The trip goes on and the server still has this person as `sharing` (it was made longer before it ended): sharing goes on, and nothing is said.
  - It was over in between: the switch is off, and that is said.
  - No answer yet: past the remembered end nothing is sent and nobody is shown, but that is not final: the switch-off, its message and its `DELETE` wait. The app goes on asking at its usual pace, on every screen, until the server has answered; only that answer decides between the two cases above. (Whoever was awake at the end and had heard from the server within the last 5 minutes knows it is over: there the switch goes off at once, as said above.)
- **Without an answer from the server for 5 minutes nobody else is on the map either**: the pins go and the list says `Not on the map`, as the person's own switch says `Paused: no signal`. They come back with the next answer. An old pin sends the group to the wrong place.
- The device's location is no longer watched when nothing needs it: the trip is over or its screen is closed, nothing is being sent, and the planner's place is not where the person is.
- The trip's screen says `The trip is over. Nobody is on the map any more.` in place of the card and the switch (also the message of `trip_over`, which older apps show). Its glowing button is `Plan a day of my own`. The strip goes. The Menu opens the trip until it is deleted: `Over` under its name, before that `4 people, until Dec 28`.
- For whoever is not in the trip yet the invite is dead (3.7), and `Invite more people` goes, unless the trip goes on.
- Leaving a trip that is over promises no way back: the question ends after `Your name is deleted from the trip.`, the message is `You left the trip.` without `Join again`, and it is not remembered as a trip that was left.
- When a trip that was over is deleted, its members read `This trip has ended.` `The host ended this trip.` is only said of one that was still going on.

**Going on after it.** If the host moves the last day, or a later day is added, the trip goes on. That puts nobody back on the map: everyone turns the switch on again. The host is shown two ways, and no glowing button changes:

- On the trip's screen, under the sentence: `Going on? Change the last day.` The link opens the sheet of `Change`.
- In `Share this day`, when the trip was over at most 7 days ago: `Send it to {trip name}` (`The trip goes on with the same people.`), before `Go together as a group`, whose line then is `Starts a new trip with a new link.`

**Until that moment** the trip goes on, also between two days:

- The strip stays on all three steps. While this person's position is being sent it says so: `You're on the group's map: {name}` + `Open it`.
- The switch, when on: `The others see you while Odyssey is open, until the trip is over.` (website: `while this page is open`).
- Whether the day shown is over is decided by the clock alone. Looking at one of its stops changes neither the sentence nor the glowing button; the stop looked at has `Directions` as a quiet button.
- When the day shown is over and its date is before the last day: `This day is over. The next one shows here once it is added.` The host's glowing button is `Plan the next day`; it goes to the steps, clearing an own day that is over (as `Plan a new day` does), and sets When to the day after the one the trip shows, at 10 AM by the clock there, or to Now when that has passed. The cell shows it and it can be changed. The new day is sent with `Send the new day to the group`. Otherwise `The day is done`, no button.
- The group sees one day at a time. When a day is sent for another date while the group's day is still going on, or still to come, whoever sends it reads `The group sees Fri, Dec 25 now, instead of Thu, Dec 24.` with `Undo`, for 12 s; `Undo` sends the earlier day again and, if the later one had moved the last day, puts that back too: a trip must not go on longer because of a day that was taken back. Then it says `The group sees Thu, Dec 24 again.`, with `The last day is now Thu, Dec 24.` after it in the same message if that moved. Otherwise as before.
- `Try again` after a day that could not be sent sends that same day to that same trip, never what is open by then. The message goes when that trip or that day is left.
- Without a day the card says `No plan yet`. The host reads `Plan a day and send it to the group.` with the glowing button `Plan a day`; guests read `It shows here by itself when someone adds one.`
- A day more than a week before the one the trip shows, or more than a week after the trip's last day, is planned as if there were no trip.
- Somebody far away: when the way to the stop takes over 3 hours, or none was found, the card says `You're about 5,570 km away.` instead of a time, and Directions opens Google Maps without a way of travelling. After a way on foot, `Go by car` stays beside it. The map opens on the group's day; `Show everyone` shows the rest.

**Two trips on one phone or in one browser.** Whoever opens, joins or starts another trip is first taken off the map of the one before, with that trip's own pass. This is tried until it worked, also after going on to the other trip, whenever they are sharing there, a position is under way, a switch-off has failed, or the server still holds a position. The state of the switch belongs to a trip, never to the whole app.

- Whoever was on the first trip's map reads once: `You're off the map of {name}.` It is said when it is true: once the switch-off has worked, also when that took a second try.
- An invite always shows first, also to somebody who is in another trip: they see the invite and join or go back, and never the other trip in its place.
- The device remembers every trip it holds a pass for that still goes on, the one opened last first (code, name, end; what an earlier version stored, a single one, is still read). A trip that is over never takes the place of one that goes on: the strip stands for the newest that does. The Menu lists those that are neither open nor in the account's list with `You're in this trip.` under the name, for guests as for hosts.
- Switching off and on again while a position is under way ends as the last press said. The answer to this device's own switch-off never undoes a later press.
- A trip that was left is remembered with its end, and the line `You left this trip. You can join again.` goes when that has passed.

**The Menu and the remembered trip** are never older than what is on screen: the open trip replaces its copy in the list, the list is asked for again when the Menu opens, and a remembered trip is asked for once at every return.

**A trip is deleted 30 days after its last day** (the owner said yes to this on 24 December 2026; it used to be 30 days after its start). When the last day moves, so does the day it is deleted, in both directions. `End the trip for everyone` still deletes it at once.

- A trip pass ends when the trip is deleted. When that day moves, the next answer to each member carries a new `tripToken`, which the client keeps instead: nobody has to join again.

**Trips without a last day** (started before this version, or by an older app): as before, over and deleted 30 days after their start, unless the host sets one (`Last day: not set` + `Change`).

**Kept by the server** for this: the trip's last day, its time zone and the moment it ends. Nothing about any person is added. A position too old to be shown (5 minutes) is erased shortly after, at any time of the trip, so closing Odyssey is enough; the switch stays as it was. The **texts** (about, privacy, cookies) say when everyone goes off the map, when positions are erased and when a trip is deleted.

**Tests**: `sharingStopsTheMomentTheTripIsOver`, `notOnePositionAfterTheEndWhenComingBack`, `aTripGoesOnBetweenTwoDays`, `aLaterDayMovesTheLastDay`, `nobodyIsPutBackOnTheMap`, `thePhonesOwnClockZoneDoesNotMatter` (phone in Tokyo, trip in Lisbon), `aWrongPhoneClockChangesNothing`, `aNightOutOnTheLastDayCounts`, `theLastDayAsksForNoNextDay`, `aTripWithoutALastDay`, `aNewPassIsKeptWhenTheTripLivesLonger`, `theStripSaysWhoSeesMe`, `aDayWithoutAClockKeepsTheTripsClock`, `startingATripWaitsForTheClockThere`, `anEmptyAnswerAboutTheClockIsAskedAgain`, `anotherTripTakesMeOffTheFirstMap`, `aFailedSwitchOffIsTriedAgainFromAnotherTrip`, `signingOutStopsEveryTrip`, `aSlowAnswerFromBeforeTheEndChangesNothing`, `theEndIsSaidOnce`, `aTripMadeLongerWhileAsleepGoesOn`, `aTripWithoutADayAsksTheHostForOne`, `theNextDayIsPlannedForTheNextDay`, `aDayLongAfterTheTripIsPlannedAlone`, `aTripThatIsOverCanGoOn`, `theTimesThereAreExplained`, `theLocationIsNotWatchedForNothing`, `theMenuShowsTheTripAsItIs`, `aRememberedTripIsAskedForAtEveryReturn`, `leavingATripThatIsOverPromisesNothing`, `oneFailedRequestAfterWakingDecidesNothing`, `nobodyStaysOnTheMapWithoutASignal`, `lookingAtAStopDoesNotUndoTheEndOfTheDay`, `replacingADayThatGoesOnCanBeUndone`, `tryingAgainSendsTheSameDayToTheSameTrip`, `goingToAnotherTripIsSaid`, `anInviteShowsAlsoInAnotherTrip`, `aTripThatIsOverDoesNotHideOneThatGoesOn`, `offAndOnAgainStaysOn`, `aTripThatWasLeftIsForgottenAtItsEnd`.

## 17. When somebody should not be there (owner's decision, 24 December 2026)

"Blocking and reporting to trip organizer needs to be a thing." Anyone with the link gets in under any name. The person who started the trip is called the organizer only where a word is needed; otherwise by name.

**The row of a person** (every one but one's own) ends with a quiet round button with three dots, `More about Sam`. It opens a sheet titled `Sam` with one list, each line with what it does under it:

- `Report Sam`: `Ana started the trip and reads it. Sam isn't told.` Not for the organizer, who would be writing to themselves.
- On the row of the organizer instead: `Something wrong with Ana?`: `Ana would read a report. Write to us instead.` It opens the contact form.
- `Block Sam`: `You don't see each other on the map any more. Sam isn't told.` Once blocked: `Unblock Sam`: `You see each other on the map again.` The row then says `Blocked` in place of `Not on the map`.
- For the organizer: `Remove Sam from the trip`: `Sam is out at once, and the link lets nobody new in.` It asks once: `Remove Sam from the trip?` `Sam's name and place on the map are deleted. The link stops working for new people until you open it again.` `Keep Sam` / `Remove Sam`.

**Reporting** is two taps. `What is wrong with Sam?` with four lines, and the tap on one sends it: `Unkind or threatening`, `Offensive name or words`, `Nobody knows this person`, `Something else`. No words to type. Under the lines, quietly: `Is it serious? Write to us as well.`, with the contact form. Then the strip: `Ana sees this now.` with `Block Sam`. When it did not get there, the sheet stays and says so.

**The day** has `Report this day` beside `Leave the trip`, for whoever did not add it and is not the organizer. The same four lines without the third, title `What is wrong with this day?`.

**The organizer** reads what was reported, never by whom:

- Anywhere: `Somebody reported Sam.` with `Look`, which opens the trip and the sheet of that person. Of a day: `Somebody reported the day.` with `Look`.
- The row says `Reported: offensive name or words` in the warning colour. The sheet begins with the same sentence, then `Remove Sam from the trip` and `Keep Sam in the trip`: `Everything is fine. The report is deleted.`, and after those the usual list.
- A day that was reported says so over its stops, with `Take this day off the trip` and `Keep it`.

**After a removal** the strip says `Sam is out of the trip.` In place of `Invite more people` the organizer reads `The link lets nobody new in.` with `Let people join again`. For everybody else `Invite more people` is gone until then. Whoever was removed reads `You're not in this trip any more.`

**Before the first name is typed** somebody agrees to the rules, by the button they press anyway: `Agree and join` and `Agree and start the trip`. Under it, always: `By joining you agree to the Terms: be kind, and use a name the others know.` (`By starting it …`) with `Terms` as a link. It cannot be passed over, and it does not speak of the privacy policy, which nobody has to agree to.

**Tests**: `aPersonIsReportedWithTwoTaps`, `theOrganizerIsToldWhatAndNotByWhom`, `theOrganizerIsNotReportedToThemselves`, `blockedPeopleDoNotSeeEachOther`, `removingClosesTheInvite`, `theInviteOpensAgain`, `whoWasRemovedIsToldSo`, `aReportedDayIsTakenOffOrKept`, `theTermsAreAgreedToBeforeAName`.
