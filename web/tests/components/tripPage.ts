import { vi } from 'vitest'
import TripScreen from '~/components/TripScreen.vue'
import type { SharedPlan, Trip, TripMember, TripStop } from '~/types/api'
import { DATE, makeMember, makeTrip, NEW_YORK_ZONE, NOW } from '../fixtures'
import { openPage, type Page, type PageOptions } from './page'

// The page behind a trip's link, as somebody who is in the trip has it.

export const CODE = 'K7M2PQ4T'
export const PATH = `/v1/trips/${CODE}`

/** It is 12:40 PM: the first is over, the group is at the second. */
export const STOPS: TripStop[] = [
  { name: 'Maritime Museum', lat: 40.706, lng: -74.003, arrive: '10:00', depart: '11:00' },
  { name: 'City Museum of Art', lat: 40.73, lng: -73.99, arrive: '12:20', depart: '13:20' },
  { name: 'Corner Market', lat: 40.72, lng: -73.98, arrive: '13:40', depart: '14:40' },
]
export const planOf = (stops: TripStop[] = STOPS, overrides: Partial<SharedPlan> = {}): SharedPlan => ({
  title: 'SoHo, Dec 23', setBy: 'Ana', setAt: '2026-12-23T17:00:00Z', plan: { date: DATE, mode: 'walk', timeZone: NEW_YORK_ZONE, stops }, ...overrides,
})
export const at = (lat: number, lng: number): TripMember['position'] => ({ lat, lng, accuracyM: 10, at: NOW.toISOString() })

export const HOST = makeMember({ isYou: false })
export const SAM = makeMember({ id: 'member-sam', displayName: 'Sam', isHost: false, isYou: true })
export const asGuest = (overrides: Partial<Trip> = {}) => makeTrip({ youAreHost: false, sharedPlan: planOf(), members: [HOST, SAM], ...overrides })
export const asHost = (overrides: Partial<Trip> = {}) => makeTrip({ sharedPlan: planOf(), members: [makeMember(), { ...SAM, isYou: false }], ...overrides })

/** The way from where somebody is to a stop, as the server tells it. */
export const routeTo = (body: { stopIndex?: number; mode?: string }) => {
  const index = body.stopIndex ?? 1
  const { name, lat, lng, arrive, depart } = STOPS[index]!
  return { stop: { index, name, lat, lng, arrive, depart }, minutes: body.mode === 'drive' ? 6 : 23, distanceMeters: 1800, encodedPolyline: null, estimated: false }
}

/** What it says, block by block. */
export function read(el: { element: Node }): string {
  const copy = el.element.cloneNode(true) as HTMLElement
  for (const block of copy.querySelectorAll('h1, h2, h3, p, label, li, button, small, .ody-switch b')) block.append(' ')
  return copy.textContent!.replace(/\s+/g, ' ').trim()
}

/** Somebody who joined earlier opens the link: they are in at once. */
export async function openTrip(trip: Trip, options: PageOptions = {}): Promise<Page> {
  const stored = { [`odyssey.trip.${CODE}`]: 'pass', ...(trip.youAreHost ? { 'odyssey.auth': 'signed-in' } : {}) }
  return openPage(TripScreen, { stored, ...options, answers: { [PATH]: { trip }, [`${PATH}/me/route`]: routeTo, ...options.answers } }, { code: CODE })
}

/** Another tab for a moment, and back: that is when a trip is asked for at once. */
export async function awayAndBack(page: Page): Promise<void> {
  const state = vi.spyOn(document, 'visibilityState', 'get')
  for (const now of ['hidden', 'visible'] as const) {
    state.mockReturnValue(now)
    document.dispatchEvent(new Event('visibilitychange'))
  }
  await page.settle()
}
