# Handoff: Odyssey — natural-language travel planner UI

## Overview
Odyssey is a traveller-facing companion (desktop + mobile web). The user types what they feel like ("I want to bike today", "museums", "I'm here and hungry"), the LLM agent detects intent, the app resolves the user's location (never assumed correct — always changeable), and a dark Google Map shows matching venues with today's opening hours. Selecting a venue draws a route line and opens a detail card.

This package covers the **approved direction: options 2a (desktop) and 2b (mobile)** in the reference file. Options 1a/1b are the earlier, plainer iteration (kept for history); 1c was discarded.

## About the Design Files
`reference/Odyssey Mockups.dc.html` is a **design reference built in HTML** — an interactive prototype showing intended look and behavior, not production code. Recreate it in the odyssey codebase's environment (or pick the framework if none exists yet — a React/Next.js + Google Maps JS API stack fits) using its patterns. Open the HTML locally to click through every state.

## Fidelity
**High-fidelity.** Colors, type, spacing, radii and motion are final. Match them closely. Copy is final unless marked.

## Design language — Nocturne (dark)
- Canvas: #0a0b14–#12141f. Panels: glass — rgba(22,24,38,.72), backdrop-filter blur(14px) saturate(1.2), 1px hairline rgba(233,233,237,.10), shadow 0 16px 40px rgba(0,0,0,.6), inset 0 1px 0 rgba(233,233,237,.06).
- Accent: #9184d9 (used as lines, glows, hairlines — never large fills). Accent text tint #d2cefd / #b5abfc.
- Warning (closing soon / manual location): #e4c78a. Muted: #9397ab, #75798c, #595d6c. Text: #e9e9ed, secondary #b2b6ca / #cfd3e5.
- Type: Inter (system-ui fallback). Headings weight 500, letter-spacing -0.01 to -0.02em. Body 13–15px. Micro labels: 10px ui-monospace, letter-spacing .12em, uppercase, #75798c (class `ody-mono`).
- Radii: pills 999px; inputs 14px; cards 16–20px; panels 18px; mobile sheet 28px top corners; mobile device 44px.
- Buttons: "glow button" — outlined accent, bg rgba(145,132,217,.08), border 1px #9184d9, radius 10px, padding 8px 16px, glow 0 0 18px rgba(145,132,217,.28). Secondary/ghost from Nocturne `styles.css` (`.btn .btn-secondary`, `.btn-ghost`).
- Chips: pill, border rgba(145,132,217,.35), bg rgba(145,132,217,.06), text #d2cefd, 12px; hover border #9184d9 + glow.
- Inputs: min-height 52px, padding 14px 18px, bg rgba(35,37,50,.7), border 1px rgba(145,132,217,.28), caret #9184d9; focus border #9184d9 + 0 0 40px rgba(145,132,217,.25).
- Min hit target on mobile: 44px.

## Screens / states (2a desktop 1180×720 reference, 2b mobile 390×844)
Both share one state machine (see below). Layout differs only in chrome.

### State A — Location gate (`needsLoc`)
Map rendered but dimmed: filter brightness(.55) saturate(.6) blur(2px), transition .6s.
- Desktop: centered glass card 520px wide, radius 20px, padding 28px 30px. Accent hairline across the top. Header row: logo ring (24px, 1.5px #9184d9 border, 10px dot) + "Odyssey" 17/500 + right-aligned mono "● Location unavailable" in #e4c78a. Title "Where are you right now?" 26px/500, lh 1.15. Body 14px #9397ab. Input + "Set →" glow button inside on the right. Chips: Lisbon · Alfama / Porto · Ribeira / Barcelona · Gràcia. Divider "or". Full-width secondary button "Try my device location again" (44px). Footnote mono: "On a VPN? Device location may point elsewhere — set it manually."
- Mobile: bottom glass sheet (28px top radius, padding 24px 22px 34px) with same content compressed: title "Where are you?" 24px, chips Lisbon / Porto / Barcelona, primary "Allow location access" 48px. Above the sheet a dashed 120px ring rotating (20s) with an amber dot marks "unknown position".

### State B — Locating (`locating`)
Centered glass toast: three pulsing dots + "Acquiring GPS fix…" (14px #cfd3e5). 1.4s in the prototype.

### State C — Main / idle (`hasLoc && idle`)
Map full brightness. On the user position: 12px white dot with accent pulse; a 260px accent ring expanding (3.4s, two staggered); a 520px conic radar sweep rgba(145,132,217,.22).
**Location pill — centered** (this is the location changer, present in every post-gate state): glass pill, 8px accent dot with glow, location name 13px/500, mono source tag ("device" in #9184d9 or "set by you" in #e4c78a), "Change ✎" 12px #b2b6ca. Click → returns to State A (keeps typed text empty, clears results). Desktop: top:20px, horizontally centered over the map, z above panels. Mobile: under the status bar (top 50px), centered, min-height 36px.
- Desktop left console: glass panel left/top/bottom 20px, width 410px, radius 18px. Header: logo + "Odyssey" + mono clock (#9184d9) right. Prompt input (padding-right 136px) with "Clear" ghost + "Plan →" glow buttons inside. Suggestion chips ×4: "I want to bike today", "Show me museums", "I'm here and hungry", "Just exploring". Below: 3 stat tiles (Weather 22° / Daylight 5h 28m · Sunset 19:48 / Radius 20 min on foot) — tiles bg rgba(233,233,237,.03), inset 1px rgba(233,233,237,.08), radius 12px, value 20px/500, label mono.
- Mobile: input (52px, glass bg rgba(22,24,38,.85), 40px arrow glow button inside) under the pill; chips Bike / Museums / Eat now / Explore. Bottom glass sheet (drag handle 36×4 #595d6c) at 150px: "Located · {name} · Change" row + helper copy "Tell me what you feel like doing…".

### State D — Thinking (`thinking`, ~1.1s)
Agent steps list (12.5px #b2b6ca, each with a 14px ring indicator; active ring #9184d9 with glow, pending #595d6c): "Understanding “{prompt}”", "Locating you · {location}", "Checking today's hours across 38 venues". Under it a 2px shimmer bar (gradient sweep, 1.4s). Mobile sheet grows to 170px.

### State E — Results (`hasResults`)
- Summary paragraph 13.5px #cfd3e5, then a row: intent label mono in accent ("Museums · today"), hairline gradient, "{n} results".
- Result rows (radius 12px, padding 12px, gap 6px, staggered 70ms fade-up): 30px square badge radius 9px with mono two-digit index ("01"); name 14.5/500; right mono "{dist} · {walk}"; kind 12px #9397ab; hours bar — 3px track rgba(233,233,237,.06) with accent segment for open window (08:00–24:00 scale) and 1px white "now" marker; status text 11px colored (open #b5abfc, closing soon #e4c78a, closed #9397ab).
- Selected row: bg rgba(145,132,217,.10), inset 1px #9184d9, glow 0 0 20px rgba(145,132,217,.15).
- Footer: glow button "Build my afternoon" + secondary "New request".
- Map pins: label pill (padding 6px 10px, radius 9px, 12px/500, mono index, status dot) with 14px hairline stem; selected pin bg #9184d9 text #161826 glow; closed venue pin bg #3f424d text #9397ab. Mobile pins are 30px square badges only.
- Route: SVG line from user position to selected pin, stroke #9184d9, dashed, animated dash offset (odyDash 1s).
- Detail card (on select): Desktop — glass, right:20px top:20px, 320px, radius 18px, padding 18px 20px: kind mono accent, name 22px/500, status row, blurb 13px #b2b6ca, 2 stat tiles (Distance / On foot), "Directions" glow + "Add to day" secondary. Mobile — inside the sheet above the list: bg rgba(145,132,217,.08), inset 1px rgba(145,132,217,.45); "Directions" (44px) + "Save".
- Mobile sheet heights: idle 150 · thinking 170 · results 320 · results+selected 440 · expanded 640px; transition .35s cubic-bezier(.2,.8,.2,1).

## Interactions
- Enter or Plan submits prompt; chips submit immediately. Empty prompt does nothing.
- Intent detection (prototype regex; production = LLM): bike|cycle → cycling; museum|gallery|art|history → museums; eat|food|hungry|lunch|dinner → eating; else → exploring.
- Row click and pin click both toggle selection. Tapping the sheet handle toggles half/full.
- Location pill → State A. Choosing a chip or typing a place sets `locDenied=true` (tag "set by you"); device fix sets it false (tag "device").
- "New request" clears prompt/results but keeps location.
- Motion: panels/rows fade-up 6px .35s ease-out (`odyUp`); radar sweep continuous; ring 3.4s; pulse 2.2s. Respect prefers-reduced-motion.

## State
`{ prompt, intent|null, thinking, sel|null, sheet:'half'|'full', loc|null, locating, locText, locDenied }` plus `now` (clock). Derived: needsLoc = !loc && !locating; idle = !thinking && !intent; hasResults; hasSel; venue status from open/close vs now (closing soon if ≤ 90 min).

## Data
Venues need: name, kind, open/close (today), lat/lng, distance, walk time, blurb. Hours status computed client-side against local time. Map: Google Maps JS API with a dark style; venue markers as custom HTML overlays (AdvancedMarkerElement) matching the pin spec.

## Assets
No raster assets. Logo is a CSS ring + dot. Nocturne tokens/classes: `reference/_ds/.../styles.css`.

## Files
- reference/Odyssey Mockups.dc.html — interactive prototype (open in a browser; sections 2a/2b are the approved design)
- reference/support.js, reference/_ds/** — runtime + design system needed to open the prototype locally
