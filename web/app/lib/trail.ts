// The way back. One entry per step a person took, so that Back (the browser's button, a swipe, the
// phone's own Back) goes one step back inside Odyssey instead of leaving it.
//
// An entry holds names and small numbers only. Never words, a place, a place id or a coordinate: it
// ends up in the browser's history, which outlives the page. The address stays the same.

export const SCREENS = ['say', 'where', 'pick', 'day'] as const
export type Screen = (typeof SCREENS)[number]

/** Everything that lies over a screen. Those of a group trip are here too: Back closes them alike. */
export const SHEETS = [
  'where', 'when', 'reach', 'mode', 'newDay', 'share', 'sent', 'signIn', 'tripName', 'menu',
  'deleteAccount', 'lastDay', 'leaveTrip', 'endTrip', 'removePlan', 'person', 'report', 'reportDay', 'removePerson',
] as const
export type Sheet = (typeof SHEETS)[number]

export interface Entry {
  /** A random number per page load: an entry of an earlier load has nothing to show any more. */
  run: number
  screen: Screen
  /** Which search is on screen, counted from 1. 0 = none. */
  n: number
  /** A row of the list is open. Which one is remembered in memory only. */
  open: boolean
  /** A stop of the day is open. The same. */
  edit: boolean
  sheet: Sheet | null
}

/** The planner's side of it: `listen` hands over the entry a person went back (or forward) to. */
export interface Trail {
  push(entry: Entry): void
  replace(entry: Entry): void
  /** One step back; the planner is told through `listen`. False = there is nothing to go back to. */
  back(): boolean
  /** What the page is on now, or null when that is not an entry of ours. */
  current(): Entry | null
  listen(show: (entry: Entry | null) => void): () => void
}

const isIndex = (value: unknown): value is number => typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= 1_000_000

/** History state can hold anything: another page's, an older version's. What does not fit is no entry. */
export function parseEntry(value: unknown): Entry | null {
  if (typeof value !== 'object' || value === null) return null
  const { run, screen, n, open, edit, sheet } = value as Record<string, unknown>
  if (!isIndex(run) || !isIndex(n) || typeof open !== 'boolean' || typeof edit !== 'boolean') return null
  if (!SCREENS.includes(screen as Screen)) return null
  if (sheet !== null && !SHEETS.includes(sheet as Sheet)) return null
  return { run, screen: screen as Screen, n, open, edit, sheet: sheet as Sheet | null }
}

/** A plain list, for the apps and for tests. */
export function memoryTrail(): Trail & { readonly entries: readonly Entry[]; readonly canGoBack: boolean } {
  const entries: Entry[] = []
  const listeners = new Set<(entry: Entry | null) => void>()
  return {
    entries,
    get canGoBack() {
      return entries.length > 1
    },
    push(entry) {
      entries.push(entry)
    },
    replace(entry) {
      entries.splice(Math.max(0, entries.length - 1), 1, entry)
    },
    back() {
      if (entries.length < 2) return false
      entries.pop()
      for (const show of listeners) show(entries.at(-1)!)
      return true
    },
    current: () => entries.at(-1) ?? null,
    listen(show) {
      listeners.add(show)
      return () => listeners.delete(show)
    },
  }
}

/** What is needed of Vue Router. */
interface Step {
  path: string
  force: true
  state: { odyssey: Record<keyof Entry, string | number | boolean | null> }
}
export interface TrailRouter {
  push(to: Step): Promise<unknown>
  replace(to: Step): Promise<unknown>
  currentRoute: { value: { path: string } }
}

/** The step the browser goes back in is announced a moment later. Longer than this, and it had nowhere to go. */
const BACK_PATIENCE_MS = 500

/**
 * The browser's history. It belongs to Vue Router, so everything goes through it: a bare
 * `history.pushState` would wipe the fields the router keeps there.
 */
export function browserTrail(router: TrailRouter): Trail {
  // One at a time. The router needs a moment for each step, and gives up the first of two that
  // are asked for together; and nothing may be added before a step back has arrived.
  let queue: Promise<unknown> = Promise.resolve()
  const next = (step: () => Promise<unknown>) => {
    queue = queue.then(step).catch(() => {})
  }

  const put = (how: 'push' | 'replace', entry: Entry) => next(() => {
    // A sheet lies over the page it was opened on, which can be a trip's. The screens are all at "/".
    const path = entry.sheet === null ? '/' : router.currentRoute.value.path
    return router[how]({ path, force: true, state: { odyssey: { ...entry } } })
  })

  const read = () => parseEntry((window.history.state as { odyssey?: unknown } | null)?.odyssey)

  return {
    push: (entry) => put('push', entry),
    replace: (entry) => put('replace', entry),
    back() {
      next(() => new Promise<void>((resolve) => {
        const done = () => {
          clearTimeout(patience)
          window.removeEventListener('popstate', done)
          resolve()
        }
        const patience = setTimeout(done, BACK_PATIENCE_MS)
        window.addEventListener('popstate', done)
        window.history.back()
      }))
      return true
    },
    current: read,
    listen(show) {
      const onPop = () => show(read())
      window.addEventListener('popstate', onPop)
      return () => window.removeEventListener('popstate', onPop)
    },
  }
}
