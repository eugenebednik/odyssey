# Odyssey: what gets in people's way

This report merges 98 findings from five reviews (phone website, desktop website, iPhone app, group trips and account, speed) into 58 problems. A second reviewer re-tested or re-read every finding: 90 held up and 8 were partly wrong. Those 8 appear here in their corrected form, marked **Corrected**.

**How far to trust it**

- Website: run in an automated Chrome with test data, at phone and desktop sizes. The map was the placeholder map.
- iPhone: the app's real screens were drawn on a Mac at iPhone sizes. Nothing ran on an iPhone or in the simulator, and nobody touched, dragged or typed.
- Android: only its code was read. "Android: in code" means nobody saw it happen.
- "Not checked" marks what nobody could test. The full list is at the end.

Source paths are relative to `ux`.

---

## 1. The ranked list

The order reflects how badly a problem hurts and how many people meet it. The main path (say it, pick, plan) comes before group trips.

### A. Stops people, loses their work, or tells them something false

**1. The Back button leaves Odyssey and everything is gone**
- Where: website, phone and desktop.
- What happens: search, results, an open place, the plan, the location dialog and the About/Privacy panel all share one address. Back goes to the previous website. Forward or reload brings an empty start, and a typed place reverts to the device's location.
- Why it hurts: Back is how people close things. One press loses a finished plan.
- Cause: there is no browser history handling outside `web/app/pages/auth/google.vue`.

**2. Small changes silently throw away results, picks and the plan**
- Where: website, phone and desktop. The apps are milder.
- What happens on the website: the following all untick every place, and remove the plan if there is one, without a message or undo.
  - one step on the distance slider, or dragging the radius on the map
  - a new date
  - a second search ("museums", then "lunch")
  - pressing the search arrow again with the same text, even on a finished plan
  - a search that fails
- Why it hurts: a day cannot be built from two ideas, and people lose choices they just made. Each repeat also costs two model calls and up to four paid Places searches.
- Cause: `runSearch()` in `web/app/lib/planner.ts` clears everything before it sends the request.
- Apps: a failed search on the iPhone also emptied the list (4 places to 0). In code, both apps keep ticks after a date or radius change, but clear them on a new search.
- Picture: `audit/desktop/94-then-lunch.png`

**3. A faraway place is judged by the visitor's own clock**
- Where: website, phone and desktop. Both apps: in code (found while merging, not run).
- What happens: with a computer on Los Angeles time, Lisbon was checked at 7:06 AM when it was 3:06 PM there. The site said "none open" and greyed out four open museums. It also says hours are checked "against this time at the place you're searching".
- Why it hurts: the main promise, what is open, is wrong and looks certain for anyone planning from home.
- Cause: the API already sends `timeZone`, but no client uses it.
- Picture: `audit/desktop/46-lisbon-now.png`

**4. The plan states a wrong opening time**
- Where: website and iPhone, both seen. Android: in code.
- What happens: a museum that opens at 9:00 AM is planned for 9:00 to 10:30 AM, with the warning "Opens at 10:46 AM, you will wait about 106 min" on the same card.
- Why it hurts: it is a false fact that contradicts the time beside it.
- Cause: the server's arrival time already includes the wait, and each client adds it again (`PlanView.vue:35`, `Plan.swift:341`, `Plan.kt:249`). The clients' tests use data the server never sends, so they pass. The API contract does not say what `arrive` means.
- Picture: `audit/verify-app/web-morning-plan.png`

**5. The plan keeps people in places after they close, without a warning**
- Where: the API, so every client. Seen on the website and in the server's answer.
- What happens: a museum that closes at 6:00 PM was planned until 6:28 PM, and in another run until 6:35 PM. Neither the plan nor the PDF mentions it, while the card beside it shows the closing time.
- Why it hurts: fitting opening hours is the reason to use the plan, and every later time is wrong too.
- Cause: `RouteOptimizer::doorCost()` accepts a stop if half the visit fits, and reports nothing.
- Picture: `audit/desktop/19-plan-stop-open.png`

**6. A finished plan cannot be changed, and the button that looks like "remove" does not remove**
- Where: website, phone and desktop.
- What happens: a stop cannot be removed, moved or shortened. Pressing "In your day ✓" turns it into "Add to day", but the stop stays in the plan and nothing says the plan is now out of date. With eight places the plan ran until 4:53 AM, with five "Likely closed" warnings and no way to drop them (place names were invented for the test).
- Why it hurts: adjusting is the first thing people do with a suggestion. Today they must go back, untick and plan again.
- Picture: `audit/desktop/95-unticked-in-plan.png`

**7. Nothing readable says that ticking places is the next step**
- Where: website and iPhone. Android: in code.
- What happens: "pick 2 places" (website) or "Tick 2+ places" (iPhone) is among the faintest text on the screen: contrast 2.12:1 on the website and 4.08:1 on the iPhone, where 4.5:1 is the usual minimum. The tick boxes have no visible label. Pressing the dimmed button does nothing. On a place card the glowing button is "Directions", which leaves Odyssey, while "Add to day" is the plain one.
- Why it hurts: a first-time visitor sees a button that looks broken and strong buttons that lead away from the goal.
- Picture: `audit/desktop/10-results-day.png`

**8. Held sideways, the next step is out of sight or out of reach**
- Where: phone website and iPhone. iPad and Android share this layout in code.
- What happens on the website (844x390): with a place open, "Add to day", "Directions" and "Plan my day" are below the screen and cannot be scrolled to. The results list is 48 px high.
- What happens on the iPhone: "Plan my day" and its hint sit after the last result. Scrolling reaches them, but nothing says they exist.
- Pictures: `audit/verify-web/l2-detail.png`, `audit/verify-app/land-results.png`

**9. The time being set cannot be read**
- Where: phone website with a 12-hour clock, the US default.
- What happens: the hour and minute boxes are 11 px wide at 390 px and 4 px at 360 px; the digits need 21 px. 10:45 shows as "1:4". Only the pill above still shows the full time.
- Picture: `audit/verify-web/t-360-1045.png`

**10. A finished plan has nowhere to go**
- Where: website, worst on the phone. One part also applies to the apps.
- What happens to a signed-out visitor:
  - The only action is "Export PDF". Nothing sends the plan as a link, although the API and both apps can and the website can open such links.
  - The plan has no directions. A stop's card starts from the visitor's position, not the previous stop: 7 minutes on the card, 18 in the plan.
  - Nothing under the plan says it can be shared with a group. On a phone, reaching sign-in means pressing "New request", which erases the plan. On the desktop the group trip button stays in view.
  - In the apps "Share plan" exists, but the group trip button is hidden until sign-in (iPhone seen; Android in code).
- Why it hurts: "take me there" and "send this to my friend" are the natural next steps.
- Picture: `audit/together/phone-11-plan-signed-out.png`

**11. The first visit asks for a location before saying what Odyssey is**
- Where: website, phone and desktop.
- What happens: the location question comes at once, over a dark page with "Finding where you are…" and no name or reason. An unanswered question holds that screen for about 12 seconds. Afterwards nothing on the start screen says the steps are: say it, pick places, get an ordered day.
- Why it hurts: people refuse private questions they do not understand, and the best part stays unknown.
- Not checked: the browser's real question.
- Picture: `audit/desktop/80-locating.png`

**12. An invite link opens on "Where are you?" and never mentions the invite**
- Where: website, when location is not allowed.
- What happens: the page asks for a place and suggests Lisbon, Porto and Barcelona. The join form appears only after a place is set.
- Why it hurts: the person came to join a friend and will think the link is broken.
- Picture: `audit/verify-web/t02-invite-gate.png`

**13. "Put me on the map" fails without a word when location is blocked**
- Where: website, group trips.
- What happens: the right explanation appears and is erased 20 to 50 ms later. The button just returns to its first state.
- Cause: a background refresh clears every error (`PlannerScreen.vue:28-33`, `groupTrip.ts`). By the code, other trip errors would vanish the same way.

**14. The location-sharing switch says the opposite of what is happening**
- Where: website, group trips.
- What happens: after a reload it says "You are on the map" but sends nothing. After switching apps it says "Put me on the map" while the others still see the person.
- Why it hurts: this is the one control that tells people who can see them.
- Not checked: a real phone. The app switch was simulated.
- Pictures: `audit/together/live-06-guest-back.png`, `audit/together/live-07-guest-reload.png`

**15. After a plan is taken off a trip, people are still told where to go**
- Where: website. Both apps look the same in code (found while merging, not run).
- What happens: 11 seconds after removal the screen still said "Head for Maritime Museum" with the route. The confirmation had promised that nobody would see the plan any more. Seen only on the phone of the member who removed it.
- Cause: `routeToStop()` stops early when there is no plan and never clears the old route.
- Picture: `audit/verify-web/t09-removed.png`

**16. After a reload the host loses the day while the guests keep it**
- Where: website, group trips.
- What happens: the host gets an empty planner and three stop names without times, route or anything to press. Guests see times, the next stop and the way there.
- Picture: `audit/together/live-01-host-reopened.png`

**17. Signing out leaves the trip open to the next person on that computer**
- Where: website, group trips. Ranked higher than its reviewer placed it, because the check found it worse than reported.
- What happens: after "Sign out" the trip's address still opens the live trip with everyone's positions. The signed-out browser could even end the host's trip.
- Cause: `signOut()` in `web/app/lib/groupTrip.ts` keeps the trip passes.

### B. Makes people stop and think

**18. The first screen offers far too much**
- Where: all. Counted: 15 controls on the phone website before the group-trip block, 22 on the iPhone. Android has the same parts in code.
- What happens: units, temperature, walk/drive, distance, clock, zoom, group trips and legal links surround the one question that matters. The place appears twice with two names ("SoHo · New York" and "Located New York"), each with its own way to change it. On the desktop the walk/drive switch moves between screens and sometimes appears twice.
- Pictures: `audit/verify-web/p01-idle.png`, `audit/verify-app/r402-idle.png`

**19. Opening a place shows too little of it, and shows it twice**
- Where: phone website and iPhone. Android: probably milder, in code.
- What happens on the phone website: the card sits above the same place in the list, so there are two ways to add it. The description is missing, and on a small phone little more than that repeated row is left of the list.
- What happens on the iPhone: the status line is sliced by the buttons, and address, hours and description are hidden with no sign that the card scrolls. There is no close button, and walk/drive appears twice.
- Picture: `audit/verify-app/r402-detail.png`

**20. The plan hides its own route**
- Where: phone website and iPhone. Android: in code.
- What happens: the plan opens so tall that the route is hidden. On the phone website about 90 px of map is left, or 37 px on a shorter screen. Tapping a stop is meant to show it on the map, but it ends up at the sheet's edge or behind it.
- Not checked: the real Google map.
- Picture: `audit/verify-app/p402-plan-stop-tapped.png`

**21. After location is refused, the main button cannot work**
- Where: website, phone and desktop.
- What happens: "Allow location access" and "Try my device location again" cannot succeed until the browser's setting is changed, and the card does not say so. The explanation appears elsewhere on the screen. The suggested cities are always Lisbon, Porto and Barcelona. "Set" with an empty field does nothing.
- Picture: `audit/desktop/08-deny-retry.png`

**22. On the iPhone, a slow "Allow" is treated as a failure**
- Where: iPhone. Android already fixed this.
- What happens: the 12-second limit runs while the person is still reading the location question. A later "Allow" is ignored, and the screen asks them to allow what they just allowed. A second tap works.
- Not checked: the real iPhone question. The app's own location code was tested with a stand-in.
- Cause: `ios/Odyssey/Services/CoreLocationProvider.swift:25`

**23. A typed place is guessed, and the search is left half done**
- Where: website, phone and desktop. Both apps also take the first match, in code (found while merging, not run).
- What happens: with three Springfields in the answer, the site picks the first without asking. There are no suggestions while typing. On the desktop the results then disappear while the request stays in the box and nothing runs. The wording is only about where you are ("Change where you are?"), not where you want to go.
- Picture: `audit/desktop/84-springfield-chosen.png`

**24. Errors stay after the problem is over and offer no "Try again"**
- Where: website, phone and desktop. The iPhone also has no retry button after a failed search.
- What happens: "OFFLINE. Can't reach Odyssey" stayed beside fresh results and even beside a finished plan. On the phone the box is 195 px wide, so its text breaks into many short lines.
- Picture: `audit/phone/i01-stale-toast.png`

**25. People cannot tell that the time can be changed, or that they changed it** (partly **Corrected**)
- Where: all.
- What happens:
  - The clock does not look like a button on the desktop, or on the iPhone before its first change.
  - On the phone website a changed time looks exactly like the live clock; the amber meant for it never shows.
  - On the desktop, until a plan is made, nothing on the results screen shows that another day is chosen, and the list can still say "today". The day does appear in the time panel and in the finished plan's heading.
  - The summary line uses 24-hour time while the rest of the page uses 12-hour time.
- Picture: `audit/desktop/86-plan-then-tomorrow.png`

**26. The advice is to search wider, but the control is not there**
- Where: website and iPhone. Android: in code.
- What happens: an empty result says "try widening it" and offers no button for it. On the phone website people must connect that with a small "Radius" button. On the desktop the only distance control left is a small tag on the map circle. On the iPhone distance can be changed only on the first screen, so the person starts over. The iPhone plan also has no walk/drive switch.
- Picture: `audit/desktop/51-empty.png`

**27. "Plan is out of date" does not say why**
- Where: website.
- What happens: after switching to driving, the plan still says "WALK 17 MIN" under a short amber line. "Export PDF" stays the brightest button and would export the old plan.
- Picture: `audit/phone/b07-plan-stale.png`

**28. A morning plan sends people out hours too early**
- Where: the API, so every client.
- What happens: planned at 6:50 AM, the day starts at once with a 24-minute walk and a 106-minute wait outside a closed museum. Nothing suggests leaving later.
- Cause: `DayPlanService.php` always starts at the requested time.

**29. The website promises things it does not do**
- Where: website texts.
  - "Odyssey sets no cookies": on the live site Cloudflare sets a one-year cookie (`cf_clearance`).
  - "Delete your account" yourself: the website has no such button. The apps do.
  - Plans can be saved: no client has a button for it.
  - Signed in, only a hover text says which account is in use, so a phone cannot show it.
- Why it hurts: these are written privacy promises.

**30. The invite does not say who sent it or for which trip**
- Where: website and iPhone. Android uses the same words in code.
- What happens: "You're invited to a trip. Say what to call you." On the phone website it sits among unrelated search controls.
- Cause: the API has no way to read a trip's name or host before joining.
- Picture: `audit/verify-web/t03-join.png`

**31. A dead trip link still says "You're invited"**
- Where: website.
- What happens: the person types a name and presses Join, and only then learns that the link is no longer valid. The invitation and an active "Join trip" button stay under the error.
- Picture: `audit/together/link-01-wrong-trip.png`

**32. The host's only visible way out of a trip is to end it for everyone**
- Where: website, group trips.
- What happens: with a trip open, "Sign out" and "Your trips" are gone. A trip started from the home page never gets its own address, so a reload seems to lose it.
- Picture: `audit/together/desktop-15-after-copy.png`

**33. Any guest can remove the host's plan, and nobody is told**
- Where: website, group trips. The same button exists in both apps' code.
- What happens: after one confirmation the plan is gone for everyone. The host's plan card simply disappears.
- Picture: `audit/together/leave-04-host-plan-gone.png`

**34. People marked "on the map" may be nowhere on the visible map**
- Where: website, group trips.
- What happens: the list said a member was on the map while her pin was far below the window. Names cannot be pressed, and there is no "show everyone".
- Not checked: the real Google map. Its code never includes members when it chooses the view.

**35. The trip shows an invite code that cannot be entered anywhere**
- Where: website. No code field was found in the apps either.
- What happens: the code is the largest text in the panel, but it works only as part of the link.

**36. The site forgets who is signed in, and invites hosts to trips they ended**
- Where: website, group trips.
- What happens: a signed-in person opening an invite must type a name again. After a trip ends, its address stays, so a reload says "You're invited to a trip".
- Cause: `web/app/pages/t/[code].vue` opens the invite before the account is known.

**37. The list and the map do not point at each other**
- Where: desktop website.
- What happens: hovering a row or a pin changes nothing on the other side. Clicking a pin selects a row that can be out of sight, and the list does not scroll to it.

**38. Place names cover each other on the map**
- Where: desktop website.
- What happens: with eight long names, labels overlapped, one was hidden completely, and pins ended up under panels or off the edge.
- Not checked: the real Google map. Names were invented for the test.
- Picture: `audit/desktop/71-dense-1440.png`

**39. The iPhone results header is cut off at every size**
- Where: iPhone. Android has the same single row in code.
- What happens: walk/drive, search name, place and "New request" share one line. It reads "MUSEUMS…", "NEW YORK…" and "New / request".
- Picture: `audit/verify-app/r402-results.png`

**40. Large text breaks the iPhone screens** (**Corrected**)
- Where: iPhone, at the largest text size the app allows.
- What happens: "New request" breaks into four lines, the first screen is slightly too wide, and a tapped place opens without its name, hours or address. Pulling the sheet up brings most of it back, so this slows people and does not block them.
- Not checked: exact wrapping on a real iPhone.
- Picture: `audit/verify-app/ax-detail.png`

**41. Keyboard and screen-reader users lose their place at every step**
- Where: website and iPhone.
- What happens on the website: focus drops to the top of the page after planning, going back or closing a card. Results and plans are not announced and have no heading. The search box is the tenth Tab stop.
- What happens on the iPhone: outside group trips the code announces nothing.
- Not checked: any real screen reader, or the on-screen keyboard covering results.

### C. Slows people down

**42. The two long waits show no real progress and cannot be stopped** (partly **Corrected**)
- Where: all.
- What happens: a search runs three steps in a row (understand, find places, choose and write) and shows nothing until the last is done. Planning does the same (travel times, advice, route). The text lines never change; only a moving strip shows that work is going on. There is no Cancel on the website. During planning the search arrow silently cancels the plan.
- Correction: facts about the candidates are ready after the second search step, but the last step also chooses which places appear (up to 8 of up to 30). An early list could change in content, not only in order. An early plan could change in both order and times.
- Not checked: how long real searches and plans take.
- Picture: `audit/verify-speed/wait-4s.png`

**43. The search box waits for a place name it does not need**
- Where: website when location is allowed. Both apps: same order in code.
- What happens: the position is known, but the box appears only after two more server calls, about 1.3 seconds later on a slow phone connection.
- Cause: `planner.ts:398` waits for the name before it sets the location.

**44. The screen is empty for about 2.5 seconds on a slow phone** (**Corrected**, first reported as 3)
- Where: phone website.
- What happens: nothing is drawn until about 164 KB of code has arrived and run.
- Measured gain: a static first screen appears about 0.8 seconds earlier, or 1.75 if the style sheets stop blocking too.
- Do not judge this page by "first contentful paint": it reports up to 1 second too late.

**45. A Cloudflare script freezes a slow phone for about 0.4 seconds**
- Where: live website.
- What happens: bot detection runs just after the first screen appears. It is not in the repository, and it also sets the cookie in problem 29.
- Not checked: which Cloudflare setting turns it on.

**46. The full Google map loads behind the first question, where it is of no use**
- Where: website, when no location is known.
- What happens: 380 of 676 KB (56%) goes to a dark, blurred map while the person should be typing. It also causes short freezes.
- Picture: `audit/verify-speed/live-phone-gate.png`

**47. Everyone downloads every screen, and files are larger than needed**
- Where: website.
- What happens: planner, group trips, sign-in and legal texts are in one file, about 65% unused on the first screen. Better compression alone would save 53 of 176 KB.
- Not checked: whether Cloudflare passes files compressed in advance through unchanged.

**48. The first visitor after a quiet period wakes the server, late**
- Where: website and API.
- What happens: the first answer took 0.88 and 1.23 seconds in two samples, then about 0.1. The page contacts the API only after all scripts have run, and it asks for two sessions where one would do.

**49. Result rows hide what people compare** (partly **Corrected**)
- Where: website and iPhone.
- What happens:
  - On the phone website, closing times are cut off in most rows. For a place that opens later, the closing time appears nowhere else in the row.
  - On iPhones up to at least 402 points wide, every row repeats the closing time and is cut off. On the largest iPhones it fits but still repeats. The type of place is always missing.
  - On the desktop, with long invented names, only 3 of 8 results fit on the screen, and nothing explains their order.
  - Walking times and plan labels are 9 to 10 px at 4.08:1 contrast.
- Pictures: `audit/phone/a05-results.png`, `audit/verify-app/r402-results.png`

**50. The grey bar cannot be dragged, and it takes taps meant for other buttons**
- Where: phone website.
- What happens: swiping up does nothing; only a tap works. Its invisible area covers the top of walk/drive and the weather button. In the results the zoom button covers the distance label.

**51. After joining a trip on a phone, the sharing switch is below the screen**
- Where: phone website, group trips.
- What happens: "Put me on the map" starts at 878 px on an 844 px screen. The same three stops are listed twice, and there are two walk/drive switches.
- Picture: `audit/together/guest-05-joined.png`

**52. Map labels show through the panel text**
- Where: website in Chrome.
- What happens: the design's background blur is missing, so street names and pin labels run behind the words.
- Cause: the build keeps only an older spelling of the blur rule that Chrome ignores (`odyssey.css:205` and `:580`).
- Not checked: Safari or a real iPhone.
- Picture: `audit/verify-web/x2-1024.png`

**53. About, Privacy, Cookies and Legal are one text of about 2,200 words**
- Where: website.
- What happens: almost ten phone screens, no list of sections, one Close button. Opened from its own address and closed, it opens again on reload. The links are missing while results or a plan are on a phone screen.

### D. Small, but noticed

**54. Prices always use euro signs on the website**, also in New York. The number of reviews has no word beside it. (`web/app/utils/format.ts:61`)

**55. A trip started from a plan gets a name nobody chose and nobody can change**, such as "Museums · today · Wed 23 Dec". "Today" is wrong the next day, and the name goes into the invite message.

**56. A mistyped address shows a bare white error page** that never says Odyssey.

**57. Two small iPhone messages mislead.** "Address copied" appears in the warning colour. **Corrected:** the "Where are you?" screen has no Privacy link; the short promise that searches do not keep the location is in the iPhone's own question, but is not repeated on this screen. Android: the same in code, though its "copied" message appears only before Android 13.

**58. Two small speed costs on the website.** Text changes to the Inter font about 0.9 seconds after it appears, because the font comes from Google. The radar never stops moving, even behind results. The graphics cost was measured on a Mac; the effect on a phone battery was not.

---

## 2. The causes behind most of them

**1. Steps are not real steps.** The website changes screens without telling the browser or the person: no history entry, no heading, no moved focus, no announcement. (1, 16, 32, 36, 41)

**2. The old is thrown away before the new arrives.** Results, picks and plan share one lifetime and are cleared before the request is sent. Picks are not treated as the person's own work. (2, 6, 10, 23, 24)

**3. The strongest thing on the screen is rarely the next step.** Settings, "Directions", "New request" and "Export PDF" outshine adding a place, planning and sharing. The instruction is the faintest text. (7, 10, 11, 12, 18, 19, 27, 30, 51)

**4. The same fact or control exists in several copies that disagree.**
- On one screen: two place names, two walk/drive switches, a card and its own row, stops listed twice.
- Between server and clients: the opening time is worked out twice.
- Between clients: the apps make plan links, keep ticks and delete accounts; the website has distance in the results, a close button on the card and a two-row header. (4, 10, 14, 18, 19, 26, 29, 39, 49, 51)

**5. Time is treated as the device's clock, not as a fact about a place and a visit.** Nobody asks whose clock it is, which day, whether it is live or chosen, or whether the visit fits between opening and closing. (3, 4, 5, 25, 28)

**6. Screens are built for short text on an upright phone.** Fixed sheet heights and one-line rows fail with 12-hour times, real names, large text or a phone held sideways. (8, 9, 19, 20, 38, 39, 40, 49)

**7. What the product says is not tied to what it does.** Messages vanish too early or never. Some buttons do nothing, a switch shows the wrong state, progress lines are fixed, and texts promise missing features. (6, 13, 14, 15, 17, 21, 22, 24, 29, 31, 35, 42)

**8. Everything waits in line for the slowest part.** The name comes before the search box, all code before the first pixel, all texts before the first result. (42, 43, 44, 46, 47, 48)

---

## 3. What must be kept

**Decided by the owner**
- Sign in with Apple is always shown, on every device. Sign-in is Apple and Google only.
- Planning works without an account and stores nothing. No cookies.
- The Nocturne look: dark, with the accent as lines and glow, never large fills.

**Works well for people**
- One plain question to start, and four suggestions that search with one tap.
- "Type a place instead" while the device is still looking. Everything works without device location.
- Changing the place loses nothing until a new place is found, and the dialog says so.
- "Plan my day" stays in view under the list on an upright phone and counts the picks.
- Ticking a place and opening it are separate, with large tap areas. Ticks also show on the map.
- Each result says its state in words ("Open until 6:00 PM"), not only by colour.
- The plan reads top to bottom as a day, including the way back. Pins take the plan's order.
- "‹ Results" keeps the ticks, and a failed "Plan my day" keeps results and ticks.
- "Likely closed when you get there" appears when a stop really does not fit.
- The plan is never recalculated behind the person's back.
- Error texts are in plain words. Only their place, timing and missing retry are wrong.
- Units, clock format and temperature follow the visitor's region.
- Distance is also given as walking time.
- The iPhone's time shortcuts (+1 h, This evening, Tomorrow 10:00).
- Good names for screen readers, visible keyboard focus, and respect for reduced motion.

**Works well in group trips**
- Joining needs only a name. Sharing a position is off until the person turns it on, and the form says so.
- Ending, leaving and removing a plan each ask once and say what will happen. Leaving can be undone.
- The guest's "Head for" card: next stop, how long it takes me, when the group is there.
- The shared-plan page and its "expired" version are the best models for other link pages.
- On the desktop, signing in keeps the plan on the screen.

**Works well for speed**
- Nothing jumps while the page loads: measured layout shift is 0.
- The desktop shows its first content in under a second. Return visits download almost no code.
- Repeated searches are cached for 15 minutes, while opening status is worked out fresh every time.
- Walking times show an estimate first and the real value later. This pattern suits other slow parts.
- Late answers to old searches are ignored.

---

## 4. Cautions for whoever fixes these

- Several problems are in the approved design file itself: "Directions" as the glowing button, the three fixed cities, fixed sheet heights and 10 px grey labels. Update `design/README.md` along with the screens.
- The palette already has a readable grey: `#9397AB` reaches 6.08:1, `#75798C` only 4.08:1.
- Change `docs/api-contract.md` first. OdysseyKit and `android/core` change together, with the same tests.
- A place name that arrives late must not go through `setLocation()` again, because that clears the results.
- The first model step also receives the place name, so a cache keyed only by text and time would ignore part of its input.
- Filtering loaded places after the distance shrinks shows fewer places than a new search would.
- The site puts the cursor in the place box by itself, so "load the map when the box gets focus" would fire at once.
- Restoring the blur roughly doubled graphics use while the radar turns (7.6% to 14.6% of one core). A denser panel costs nothing.
- Do not start extra Places searches to save time: the hosting notes put Places at 86% of the cost per user.

## 5. Questions only the owner can answer

1. Cloudflare's bot detection: switch it off for this site, or say in the cookie text that it sets a cookie?
2. Account deletion and saved plans: add them to the website, or change the text?
3. May an invite show the trip's name and the host's name to anyone who has the link?
4. Who may remove a shared plan: only the host and whoever added it, or everyone?
5. May the radar stop when nothing is happening?
6. Is it worth paying to keep one API machine always awake?

## 6. Not checked by anyone

- Real phones, Safari, Firefox, the on-screen keyboard, touch gestures and real screen readers.
- The iPhone app on a device or in the simulator: launch time, scrolling, battery, real taps and iPad layouts.
- Android in any form other than its code.
- The real Google map with results, a plan or trip members on it.
- How long real searches and plans take, and how real summaries read. Live searches were not allowed because they cost money.
- The real location questions of browsers and phones.
- Real Apple and Google sign-in screens. The reviews used stand-ins.
- Large groups, lost connections during a trip, and links or positions expiring after their time limit.
