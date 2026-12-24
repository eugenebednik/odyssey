import { describe, expect, it, vi } from 'vitest'
import PlanLinkView from '~/components/PlanLinkView.vue'
import PlannerScreen from '~/components/PlannerScreen.vue'
import type { PlanLink } from '~/types/api'
import { ART, LISBON_ZONE, makeContext, makePlanLink, makeTrip } from '../fixtures'
import { failure, focused, glowing, NEVER, openPage, withList, words, type Page, type PageOptions } from './page'

const ID = 'TEFMWCXEPR'
const PATH = `/v1/plans/shared/${ID}`
/** It is Wednesday, December 23, 12:40 PM: the first stop is over, the second is next. */
async function open(link: PlanLink | Error | Response | Promise<never> = makePlanLink(), options: PageOptions = {}) {
  const answer = link instanceof Error || link instanceof Response || link instanceof Promise ? link : { sharedPlan: link }
  return openPage(PlanLinkView, { ...options, answers: { [PATH]: answer, ...options.answers } }, { id: ID })
}
const zoneAsked = (page: Page) => page.asked.filter((a) => a.what === 'POST /v1/context').map((a) => a.body)
const hrefs = (page: Page) => page.view.findAll('[data-test="leg-directions"]').map((link) => new URL(link.attributes('href')!).searchParams)

describe('a day somebody sent', () => {
  it('has the stops, their times and the way to each, and nothing to change', async () => {
    const page = await open(makePlanLink(), { wide: true })
    await focused('SoHo, Dec 23')
    expect(words(page.find('day-when'))).toBe('Wed, Dec 23, 11 AM – 2:17 PM')
    expect(page.text()).toContain('2 stops, on foot.')
    expect(page.view.findAll('[data-test="stop"]').map((stop) => [stop.get('b').text(), words(stop.get('[data-test="stop-time"]')), stop.get('[data-test="stop-stay"]').text()])).toEqual([
      ['Maritime Museum', '11 AM – 12:30 PM', 'History'], ['City Museum of Art', '12:47 – 2:17 PM', 'Art museum'],
    ])
    expect(page.view.find('button[data-test="stop-open"]').exists()).toBe(false)
    expect(page.view.findAll('[data-test="leg"]').map((leg) => leg.get('span').text())).toEqual(['Getting there', 'On foot'])
    expect(page.view.emitted('title')).toEqual([['SoHo, Dec 23']])
  })

  it('the way to the first stop starts where they are, the next one at the stop before', async () => {
    const page = await open(makePlanLink({ mode: 'drive' }), { wide: true })
    const [first, second] = hrefs(page)
    expect(first!.has('origin')).toBe(false)
    expect(first!.get('travelmode')).toBe('driving')
    expect(second!.get('origin')).toBe('40.716374,-73.984176')
    expect(second!.get('destination')).toBe('40.727838,-73.995807')
  })

  it('a day an older app sent, without times or a date, is a list of stops', async () => {
    const page = await open(makePlanLink({ date: undefined, mode: undefined, stops: [{ name: 'Miradouro', lat: 38.71, lng: -9.13 }] }, { title: 'Lisbon' }))
    expect(page.view.get('h1').text()).toBe('Lisbon')
    expect(page.find('day-when').exists()).toBe(false)
    expect(page.find('stop-time').exists()).toBe(false)
    expect(page.text()).toContain('1 stop, on foot.')
    expect(glowing(page)).toEqual(['Plan a day of my own'])
  })

  it('on a phone, on that day, the next stop glows', async () => {
    const page = await open()
    expect(glowing(page)).toEqual(['Directions to stop 2City Museum of Art'])
    expect(new URL(page.find('main').attributes('href')!).searchParams.get('destination')).toBe('40.727838,-73.995807')
    // There already: the same directions are not on the line once more.
    expect(hrefs(page)).toHaveLength(1)
    expect(page.find('own-day').text()).toBe('Plan a day of my own')
  })

  it.each<[string, PlanLink, PageOptions]>([
    ['on a computer', makePlanLink(), { wide: true }],
    ['on another day', makePlanLink({ date: '2026-12-27' }), {}],
    ['a day that is over', makePlanLink({ date: '2026-12-20' }), {}],
  ])('%s, a day of their own does', async (_, link, options) => {
    const page = await open(link, options)
    expect(glowing(page)).toEqual(['Plan a day of my own'])
    // Once is enough.
    expect(page.find('own-day').exists()).toBe(false)
  })

  it('goes by the clock at the place, which is asked for when it matters, with the place in the body', async () => {
    const context = { '/v1/context': makeContext({ timeZone: LISBON_ZONE }) }
    // 5:40 PM in Lisbon: the day there is over.
    const page = await open(makePlanLink(), { answers: context })
    expect(zoneAsked(page)).toEqual([{ location: { lat: 40.716374, lng: -73.984176 }, localTime: '2026-12-23T12:40' }])
    expect(glowing(page)).toEqual(['Plan a day of my own'])
    expect(page.asked.every((a) => !a.what.includes('40.7'))).toBe(true)
  })

  it('is not asked for on a computer, nor for a day next week', async () => {
    expect(zoneAsked(await open(makePlanLink(), { wide: true }))).toEqual([])
    expect(zoneAsked(await open(makePlanLink({ date: '2026-12-30' })))).toEqual([])
  })

  it("without that answer, this phone's own clock has to do", async () => {
    const page = await open(makePlanLink(), { answers: { '/v1/context': new Error('offline') } })
    expect(glowing(page)).toEqual(['Directions to stop 2City Museum of Art'])
  })

  it('has no menu entry "My day" and no steps: it is not theirs', async () => {
    const page = await open()
    expect(page.find('step-1').exists()).toBe(false)
    expect(page.view.get('.ody-top').text()).toContain('Odyssey')
    expect(page.view.get('.ody-top').text()).not.toContain('My day')
  })
})

describe('on from a day somebody sent', () => {
  it('a group trip can be started with it: the stops of the link, not the day of whoever opens it', async () => {
    const page = await open(makePlanLink(), { wide: true })
    await page.press('start-group')
    expect(page.planner.sheet).toBe('signIn')
    expect(page.trips.startWith).toMatchObject({ name: 'SoHo, Dec 23', title: 'SoHo, Dec 23', plan: { date: '2026-12-23', mode: 'walk', timeZone: 'America/New_York', stops: makePlanLink().plan.stops } })
    page.view.unmount()
    expect(page.trips.startWith).toBeNull()
  })

  it('startingATripWaitsForTheClockThere', async () => {
    const trip = makeTrip()
    const trips = (body: unknown) => (body ? { trip, tripToken: 'pass' } : { trips: [] })
    const page = await open(makePlanLink(), { wide: true, stored: { 'odyssey.auth': 'signed-in' }, answers: { '/v1/trips': trips, '/v1/trips/K7M2PQ4T/plan': { trip } } })
    const sent = (what: string) => page.asked.filter((a) => a.what === what).map((a) => a.body)
    let know!: (answer: unknown) => void
    page.answers['/v1/context'] = new Promise((resolve) => (know = resolve))
    await page.press('start-group')
    await page.view.get('#ody-trip-form').trigger('submit')
    await page.settle()
    expect([words(page.find('trip-start')), sent('POST /v1/trips')]).toEqual(['Starting the trip…', []])
    know(makeContext({ timeZone: LISBON_ZONE }))
    await page.settle()
    expect(sent('POST /v1/trips')).toMatchObject([{ timeZone: LISBON_ZONE }])
    expect(sent('PUT /v1/trips/K7M2PQ4T/plan')).toMatchObject([{ plan: { timeZone: LISBON_ZONE } }])
  })

  it('anEmptyAnswerAboutTheClockIsAskedAgain', async () => {
    const page = await open(makePlanLink(), { answers: { '/v1/context': makeContext({ timeZone: null }) } })
    expect(zoneAsked(page)).toHaveLength(1)
    // When the trip is wanted, and once more when it is started.
    page.answers['/v1/context'] = new Error('offline')
    await page.press('start-group')
    expect(zoneAsked(page)).toHaveLength(2)
    page.answers['/v1/context'] = makeContext({ timeZone: LISBON_ZONE })
    await page.trips.startWith!.clock()
    expect([page.trips.startWith!.plan.timeZone, zoneAsked(page).length]).toEqual([LISBON_ZONE, 3])
    // Now it is known.
    await page.trips.startWith!.clock()
    expect(zoneAsked(page)).toHaveLength(3)
  })

  it('whoever has a day of their own goes back to it', async () => {
    const first = await withList(await openPage(PlannerScreen))
    await first.press('add', 0)
    await first.press('add', 1)
    await first.press('main')
    const page = await open(makePlanLink({ date: '2026-12-27' }))
    expect(glowing(page)).toEqual(['Back to my day'])
    // Looking at somebody else's day changes nothing about it.
    expect(page.planner.day!.response.stops.map((stop) => stop.id)).toContain(ART.id)
  })
})

describe('a link that does not open', () => {
  it('is not one with a full stop behind it', async () => {
    const page = await openPage(PlanLinkView, { answers: { [PATH]: { sharedPlan: makePlanLink() } } }, { id: `${ID}).` })
    expect(page.asked.map((a) => a.what)).toContain(`GET ${PATH}`)
    expect(page.view.findAll('[data-stop]').length).toBeGreaterThan(0)
  })

  it('any more: says so, and what to do', async () => {
    const page = await open(failure(404, 'shared_plan_not_found'))
    await focused("This link doesn't work any more")
    expect(page.text()).toContain('Shared days are deleted after 30 days. Ask your friend to send it again.')
    expect(glowing(page)).toEqual(['Plan a day of my own'])
  })

  it('right now: "Try again" opens it', async () => {
    const page = await open(new Error('offline'))
    await focused("I couldn't open this day")
    expect(page.find('link-trouble').text()).not.toBe('')
    expect(glowing(page)).toEqual(['Try again'])
    page.answers[PATH] = { sharedPlan: makePlanLink() }
    await page.press('link-retry')
    await focused('SoHo, Dec 23')
  })

  it('yet: says what is happening', async () => {
    const page = await open(NEVER)
    expect(page.view.get('h1').text()).toBe('Opening the day')
    expect(glowing(page)).toEqual([])
  })
})

it('a pin on the map shows its stop', async () => {
  const page = await open(makePlanLink(), { wide: true })
  page.view.getComponent({ name: 'AppFrame' }).vm.$emit('press', 'stop 1')
  await page.settle()
  await vi.waitFor(() => expect(page.view.findAll('[data-test="stop"]').map((stop) => stop.classes().includes('is-hot'))).toEqual([false, true]))
})
