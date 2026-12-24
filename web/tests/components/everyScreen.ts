import { vi } from 'vitest'
import type { Component } from 'vue'
import PlanLinkView from '~/components/PlanLinkView.vue'
import PlannerScreen from '~/components/PlannerScreen.vue'
import TripScreen from '~/components/TripScreen.vue'
import type { Trip } from '~/types/api'
import { ANA, ART, DATE, DESIGN, KITCHEN, LISBON, makeHours, makeMember, makePlanLink, makeResponse, MARITIME, MARKET, onDates, SPRINGFIELDS } from '../fixtures'
import { asGuest, asHost, CODE, PATH, planOf, routeTo, SAM, STOPS } from './tripPage'
import { failure, NEVER, say, withList, type Page, type PageOptions } from './page'

// Every screen there is, and how a person gets to it. `oneGlow.test.ts` opens them all. A new screen
// or a new sheet belongs into this list.

export interface Screen {
  name: string
  open: (page: Page) => Promise<unknown>
  /** What glows, from its first word. Null = nothing to press next: a plain sentence, or a choice. */
  glow: string | null
  component?: Component
  props?: Record<string, unknown>
  options?: PageOptions
}

const nothing = async () => {}
const denied: PageOptions = { permission: 'denied' }
/** Two places picked, and the day of them. */
async function withDay(page: Page) {
  await withList(page)
  await page.press('add', 0)
  await page.press('add', 1)
  await page.press('main')
}

const sharedDay = (answer: unknown, options: PageOptions = {}) =>
  ({ component: PlanLinkView, props: { id: 'TEFMWCXEPR' }, options: { ...options, answers: { '/v1/plans/shared/TEFMWCXEPR': answer } } })

const signsIn: PageOptions = { answers: { '/v1/auth/sign-in': { token: 'signed-in', account: ANA } } }
/** Somebody who is in the trip already. */
const tripPage = (trip: Trip | Error): Pick<Screen, 'component' | 'props' | 'options'> => ({
  component: TripScreen, props: { code: CODE }, options: { stored: { [`odyssey.trip.${CODE}`]: 'pass' }, answers: { [PATH]: trip instanceof Error ? trip : { trip }, [`${PATH}/me/route`]: routeTo } },
})

/** The day on the trip is over, and it goes on until the 28th. */
/** Somebody reported Sam, and somebody the day. */
const REPORTED = { sharedPlan: planOf(undefined, { reports: ['unkind'] }), members: [makeMember(), { ...SAM, isYou: false, reports: ['offensive'] }] }
const DAY_DONE: Partial<Trip> = { sharedPlan: planOf(STOPS.slice(0, 1)), lastDay: '2026-12-28', endsAt: '2026-12-29T05:00:00Z' }

export const SCREENS: Screen[] = [
  // Say it
  { name: 'first visit', open: nothing, glow: 'Search' },
  { name: 'first visit, nothing typed', open: (p) => say(p, '  '), glow: 'Search' },
  { name: 'later', open: async (p) => p.planner.setPlace(LISBON), glow: 'Search' },
  { name: 'later, with places picked', open: async (p) => { await withList(p); await p.press('add'); p.planner.goTo('say') }, glow: 'Search' },
  { name: 'later, with a day to plan', open: async (p) => { await withList(p); await p.press('add', 0); await p.press('add', 1); p.planner.goTo('say') }, glow: 'Plan my day' },
  { name: 'later, with a day to plan and words typed', open: async (p) => { await withList(p); await p.press('add', 0); await p.press('add', 1); p.planner.goTo('say'); await p.settle(); await p.find('words').setValue('lunch') }, glow: 'Search' },
  // Where
  { name: 'where', open: (p) => say(p, 'museums'), glow: 'Use my location' },
  { name: 'where, a place typed', open: async (p) => { await say(p, 'museums'); await p.find('place').setValue('Lisbon') }, glow: 'Look here' },
  { name: 'where, the browser is asking', open: async (p) => { await say(p, 'museums'); await p.press('use-location') }, glow: null },
  { name: 'where, location blocked', open: (p) => say(p, 'museums'), glow: 'Look here', options: denied },
  { name: 'where, no position', open: async (p) => { await say(p, 'museums'); await p.press('use-location'); p.device.failed(2) }, glow: 'Look here' },
  {
    name: 'where, several of that name', glow: null,
    open: async (p) => { p.answers['/v1/locations/search'] = { results: SPRINGFIELDS }; await say(p, 'museums'); await p.find('place').setValue('Springfield'); await p.view.find('.ody-where form').trigger('submit') },
  },
  // Pick places
  { name: 'looking for the first time', open: async (p) => { p.answers['/v1/venues/search'] = NEVER; p.planner.setPlace(LISBON); await say(p, 'museums') }, glow: null },
  { name: 'list', open: withList, glow: null },
  { name: 'list, one picked', open: async (p) => { await withList(p); await p.press('add') }, glow: null },
  { name: 'list, two picked', open: async (p) => { await withList(p); await p.press('add', 0); await p.press('add', 1) }, glow: 'Plan my day' },
  { name: 'list, two picked and a third open', open: async (p) => { await withList(p); await p.press('add', 0); await p.press('add', 1); await p.press('row-open', 2) }, glow: 'Add' },
  { name: 'list, one that is picked open', open: async (p) => { await withList(p); await p.press('add', 0); await p.press('add', 1); await p.press('row-open', 1) }, glow: 'Plan my day' },
  { name: 'list, a closed one open', open: async (p) => { await withList(p, [ART, { ...KITCHEN, hours: makeHours([]) }]); await p.press('row-open', 1) }, glow: null },
  { name: 'list, everything closed', open: (p) => withList(p, [{ ...ART, hours: onDates(makeHours(), { [DATE]: [] }) }]), glow: 'See what' },
  { name: 'list, never open', open: (p) => withList(p, [{ ...ART, hours: makeHours([]) }]), glow: null },
  { name: 'looking again', open: async (p) => { await withList(p); p.answers['/v1/venues/search'] = NEVER; await say(p, 'lunch') }, glow: null },
  { name: 'nothing found', open: async (p) => { p.answers['/v1/venues/search'] = makeResponse([]); p.planner.setPlace(LISBON); await say(p, 'pottery class') }, glow: 'Look within a 45 min walk' },
  { name: 'first search failed', open: async (p) => { p.answers['/v1/venues/search'] = new Error('offline'); p.planner.setPlace(LISBON); await say(p, 'museums') }, glow: 'Try again' },
  {
    name: 'search failed over a list, two picked and a third open', glow: 'Try again',
    open: async (p) => { await withList(p, [ART, DESIGN, MARITIME, MARKET]); await p.press('add', 0); await p.press('add', 1); p.answers['/v1/venues/search'] = new Error('offline'); await say(p, 'lunch'); await p.press('row-open', 2) },
  },
  { name: 'too many searches', open: async (p) => { await withList(p); p.answers['/v1/venues/search'] = failure(429, 'rate_limited', { 'Retry-After': '20' }); await say(p, 'lunch') }, glow: null },
  { name: 'the day failed', open: async (p) => { p.answers['/v1/plans'] = failure(502, 'upstream_failed'); await withDay(p) }, glow: 'Try again' },
  // The choices behind the cells
  { name: 'when', open: async (p) => { await withList(p); await p.press('cell-when') }, glow: null },
  { name: 'when, another day', open: async (p) => { await withList(p); await p.press('cell-when'); await p.press('when-other') }, glow: 'Use this time' },
  { name: 'how far', open: async (p) => { await withList(p); await p.press('cell-reach') }, glow: null },
  { name: 'another place', open: async (p) => { await withList(p); await p.press('cell-where') }, glow: 'Use my location' },
  { name: 'a far place', open: async (p) => { await withList(p); await p.press('add'); await p.press('cell-where'); p.planner.setPlace(LISBON) }, glow: 'Start a new day in Alfama' },
  // Your day
  { name: 'working out the first day', open: async (p) => { p.answers['/v1/plans'] = NEVER; await withDay(p) }, glow: null },
  { name: 'day, on a phone', open: withDay, glow: 'Directions to stop 1' },
  { name: 'day, on a computer', open: withDay, glow: 'Share this day', options: { wide: true } },
  { name: 'day, a stop open', open: async (p) => { await withDay(p); await p.press('stop-open', 1) }, glow: 'Directions to stop 1' },
  { name: 'day, a stop open, on a computer', open: async (p) => { await withDay(p); await p.press('stop-open', 1) }, glow: 'Share this day', options: { wide: true } },
  { name: 'day, a change just made', open: async (p) => { await withDay(p); await p.press('stop-open', 1); p.answers['/v1/plans'] = NEVER; await p.press('stay-longer') }, glow: 'Directions to stop 1' },
  { name: 'day, worked out again', open: async (p) => { await withDay(p); p.answers['/v1/plans'] = NEVER; await p.press('cell-mode'); await p.press('mode-drive') }, glow: null },
  { name: 'day, not worked out again', open: async (p) => { await withDay(p); p.answers['/v1/plans'] = new Error('offline'); await p.press('cell-mode'); await p.press('mode-drive') }, glow: 'Directions to stop 1' },
  { name: 'day, not worked out for other places', open: async (p) => { await withDay(p); await p.press('step-2'); await p.press('add', 2); p.answers['/v1/plans'] = new Error('offline'); await p.press('main') }, glow: 'Try again' },
  { name: 'day, of yesterday', open: async (p) => { await withDay(p); vi.setSystemTime(new Date('2026-12-24T15:00:00Z')); p.planner.tick() }, glow: 'Plan a new day' },
  { name: 'how to get around', open: async (p) => { await withDay(p); await p.press('cell-mode') }, glow: null },
  { name: 'share', open: async (p) => { await withDay(p); await p.press('main') }, glow: 'Send a link', options: { wide: true } },
  { name: 'share, on a phone', open: async (p) => { await withDay(p); await p.press('share') }, glow: 'Send a link' },
  {
    name: 'a link that is ready', glow: 'Copy the link', options: { wide: true },
    open: async (p) => { p.answers['/v1/plans/shared'] = { sharedPlan: { id: 'TEFMWCXEPR', shareUrl: 'https://odyssey.example/p/TEFMWCXEPR', expiresAt: '2027-01-22T17:40:00Z' } }; await withDay(p); await p.press('main'); await p.press('send-link') },
  },
  { name: 'day cleared', open: async (p) => { await withDay(p); await p.press('clear-day') }, glow: 'Search' },
  // A day somebody sent
  { name: 'shared day, on a phone', open: nothing, glow: 'Directions to stop 2', ...sharedDay({ sharedPlan: makePlanLink() }) },
  { name: 'shared day, on a computer', open: nothing, glow: 'Plan a day of my own', ...sharedDay({ sharedPlan: makePlanLink() }, { wide: true }) },
  { name: 'shared day, dead link', open: nothing, glow: 'Plan a day of my own', ...sharedDay(failure(404, 'shared_plan_not_found')) },
  { name: 'shared day, offline', open: nothing, glow: 'Try again', ...sharedDay(new Error('offline')) },
  { name: 'shared day, on its way', open: nothing, glow: null, ...sharedDay(NEVER) },
  // Menu and group trip
  { name: 'menu', open: (p) => p.press('menu'), glow: null },
  { name: 'menu, signed in', open: async (p) => { await p.press('menu'); await p.press('sign-in-apple') }, glow: null, options: signsIn },
  { name: 'delete the account', open: async (p) => { await p.press('menu'); await p.press('sign-in-apple'); await p.press('delete-account') }, glow: null, options: signsIn },
  { name: 'sign in to start a trip', open: async (p) => { await withDay(p); await p.press('share'); await p.press('go-together') }, glow: null },
  { name: 'the name of a trip', open: async (p) => { await withDay(p); await p.press('share'); await p.press('go-together'); await p.press('sign-in-google') }, glow: 'Agree and start the trip', options: signsIn },
  { name: 'trip', open: nothing, glow: 'Directions to the group', ...tripPage(asGuest()) },
  { name: 'trip, another stop', open: async (p) => { await p.view.findAll('[data-test=trip-stop] button')[2]!.trigger('click') }, glow: 'Directions to stop 3', ...tripPage(asGuest()) },
  { name: 'trip, the host is alone', open: nothing, glow: 'Send the invite', ...tripPage(asHost({ members: [makeMember()] })) },
  { name: 'trip, no plan', open: nothing, glow: null, ...tripPage(asGuest({ sharedPlan: null })) },
  { name: 'trip, no plan, the host', open: nothing, glow: 'Plan a day', ...tripPage(asHost({ sharedPlan: null })) },
  { name: 'trip, the menu', open: (p) => p.press('menu'), glow: null, ...tripPage(asGuest()) },
  { name: 'leave the trip', open: (p) => p.press('leave'), glow: null, ...tripPage(asGuest()) },
  { name: 'end the trip', open: (p) => p.press('end'), glow: null, ...tripPage(asHost()) },
  { name: 'take the day off', open: (p) => p.press('take-off'), glow: null, ...tripPage(asHost()) },
  { name: 'one of the people', open: (p) => p.press('more'), glow: null, ...tripPage(asHost()) },
  { name: 'report the host', open: (p) => p.press('more'), glow: null, ...tripPage(asGuest()) },
  { name: 'report the day', open: (p) => p.press('report-day'), glow: null, ...tripPage(asGuest()) },
  { name: 'remove somebody', open: async (p) => { await p.press('more'); await p.press('remove') }, glow: null, ...tripPage(asHost()) },
  { name: 'trip, a person and the day reported', open: nothing, glow: 'Directions to the group', ...tripPage(asHost(REPORTED)) },
  { name: 'the last day of the trip', open: (p) => p.press('change-last-day'), glow: 'Save', ...tripPage(asHost()) },
  { name: 'trip, between two days', open: nothing, glow: null, ...tripPage(asGuest(DAY_DONE)) },
  { name: 'trip, between two days, the host', open: nothing, glow: 'Plan the next day', ...tripPage(asHost(DAY_DONE)) },
  { name: 'trip, over', open: nothing, glow: 'Plan a day of my own', ...tripPage(asGuest({ over: true })) },
  { name: 'trip, over, the host', open: nothing, glow: 'Plan a day of my own', ...tripPage(asHost({ over: true })) },
  { name: 'trip, offline', open: nothing, glow: 'Try again', ...tripPage(new Error('offline')) },
  { name: 'invite', open: nothing, glow: 'Agree and join', component: TripScreen, props: { code: 'K7M2PQ4T' }, options: { answers: { '/v1/trips/K7M2PQ4T/open': { open: true } } } },
  { name: 'dead invite', open: nothing, glow: 'Plan a day of my own', component: TripScreen, props: { code: 'K7M2PQ4T' }, options: { answers: { '/v1/trips/K7M2PQ4T/open': failure(404, 'trip_not_found') } } },
]

export const componentOf = (screen: Screen) => screen.component ?? PlannerScreen
