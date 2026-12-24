import { describe, expect, it, vi } from 'vitest'
import PlannerScreen from '~/components/PlannerScreen.vue'
import type { Trip, TripPlan } from '~/types/api'
import { ART, DATE, LISBON_ZONE, makeContext, makeTrip, MARITIME, NEW_YORK_ZONE, SOHO } from '../fixtures'
import { failure, focused, glowing, NEVER, openPage, withList, words, type Page, type PageOptions } from './page'

const LINKS = '/v1/plans/shared'
const PDF = '/v1/plans/pdf'
const URL_OF_LINK = 'https://odyssey.example/p/TEFMWCXEPR'
/** As the server answers. */
const MADE = { sharedPlan: { id: 'TEFMWCXEPR', shareUrl: URL_OF_LINK, expiresAt: '2027-01-22T17:40:00Z' } }

/** "Share this day" is open, on a computer that can copy or on a phone with a menu of its own. */
async function withSheet(options: PageOptions = {}, abilities: { copy?: (text: string) => Promise<void>; share?: (data: ShareData) => Promise<void> } = {}) {
  const page = await withList(await openPage(PlannerScreen, { ...options, answers: { [LINKS]: MADE, ...options.answers } }))
  Object.assign(navigator, abilities.share && { share: abilities.share }, abilities.copy && { clipboard: { writeText: abilities.copy } })
  await page.press('add', 0)
  await page.press('add', 1)
  await page.press('main')
  await page.press(options.wide ? 'main' : 'share')
  return page
}
const links = (page: Page) => page.asked.filter((a) => a.what === `POST ${LINKS}`)
const title = (page: Page) => page.find('sheet').get('h2').text()

describe('what can become of a day', () => {
  it('a link first, then a group trip and a file, and what each of them is', async () => {
    const page = await withSheet({ wide: true })
    expect(title(page)).toBe('Share this day')
    expect(page.find('sheet').text()).toContain('A link shows the stops and times for 30 days. It never shows where you start.')
    expect(glowing(page)).toEqual(['Send a link'])
    expect(page.view.findAll('.ody-list-row').map((row) => row.get('span').text())).toEqual([
      "Go together as a groupEveryone sees this day and, if they want, each other on the map. You sign in, they don't.",
      'Save as PDFTo print, or to read without a signal.',
    ])
  })

  it('a group trip: signing in comes first for who is not signed in', async () => {
    const page = await withSheet({ wide: true })
    await page.press('go-together')
    expect(page.planner.sheet).toBe('signIn')
  })

  it('whoever has a trip already opens that one, and is not asked to start another', async () => {
    const page = await hosting()
    await page.press('share')
    expect(title(page)).toBe('Share this day')
    expect(page.find('go-together').exists()).toBe(false)
    expect(words(page.find('open-trip'))).toBe('Open your group tripSoHo, Dec 23')
    expect(page.find('save-pdf').exists()).toBe(true)
    await page.press('open-trip')
    await vi.waitFor(() => expect(window.location.pathname).toBe('/t/K7M2PQ4T'))
  })

  it('a trip whose day has passed is not the one for a new day', async () => {
    const page = await hosting({ ...OLD_DAY, setAt: '2026-12-22T13:41:00Z', plan: { ...OLD_DAY.plan, date: '2026-12-22' } })
    expect(glowing(page)).toEqual(['Share this day'])
    await page.press('main')
    expect(page.find('go-together').exists()).toBe(true)
  })

  it('nor is a trip that is weeks away the one for today', async () => {
    const page = await hosting({ ...OLD_DAY, plan: { ...OLD_DAY.plan, date: '2027-01-10' } })
    expect(glowing(page)).toEqual(['Share this day'])
    await page.press('main')
    expect(page.find('go-together').exists()).toBe(true)
  })

  it('aDayLongAfterTheTripIsPlannedAlone', async () => {
    // It ended on the 15th, and nobody has told this page yet that it is over.
    const page = await hosting({ ...OLD_DAY, plan: { ...OLD_DAY.plan, date: '2026-12-15' } }, { lastDay: '2026-12-15' })
    expect(glowing(page)).toEqual(['Share this day'])
    await page.press('main')
    expect([page.find('go-together').exists(), page.find('open-trip').exists(), page.find('send-on').exists()]).toEqual([true, false, false])
  })

  it('aTripThatIsOverCanGoOn', async () => {
    const over = { lastDay: '2026-12-22', timeZone: NEW_YORK_ZONE, endsAt: '2026-12-23T05:00:00Z', over: true }
    const page = await hosting(OLD_DAY, over)
    // The glowing button stays what it is; the choice comes first in the sheet.
    expect(glowing(page)).toEqual(['Share this day'])
    await page.press('main')
    expect(glowing(page)).toEqual(['Send a link'])
    expect(page.view.findAll('.ody-list-row').map((row) => row.get('span').text())).toEqual([
      'Send it to SoHo, Dec 23The trip goes on with the same people.', 'Go together as a groupStarts a new trip with a new link.', 'Save as PDFTo print, or to read without a signal.',
    ])
    const answer = page.answers[TRIP_DAY]
    page.answers[TRIP_DAY] = new Error('offline')
    await page.press('send-on')
    expect(words(page.find('sheet'))).toContain("That didn't work. You seem to be offline.")
    page.answers[TRIP_DAY] = answer
    await page.press('send-on')
    expect(page.find('sheet').exists()).toBe(false)
    expect(words(page.find('message'))).toBe('The group sees this day now.')
    expect(page.asked.filter((a) => a.what.endsWith(TRIP_DAY))).toHaveLength(2)
    expect(page.trips.running?.code).toBe('K7M2PQ4T')

    // Closed while it is being sent: another sheet that is open by then stays open.
    localStorage.clear()
    const slow = await hosting(OLD_DAY, over)
    await slow.press('main')
    let go!: () => void
    const wait = new Promise<void>((resolve) => (go = resolve))
    const put = slow.answers[TRIP_DAY] as (body: unknown) => unknown
    slow.answers[TRIP_DAY] = (body: unknown) => wait.then(() => put(body))
    await slow.press('send-on')
    expect(words(slow.find('send-on'))).toContain('Sending the new day.')
    await slow.press('close')
    await slow.press('menu')
    go()
    await slow.settle()
    expect([slow.planner.sheet, slow.trips.running?.code]).toEqual(['menu', 'K7M2PQ4T'])

    // Its last week is over as well, or the trip is somebody else's: only the usual choice.
    for (const other of [{ ...over, lastDay: '2026-12-16', endsAt: '2026-12-16T05:00:00Z' }, { ...over, youAreHost: false }]) {
      localStorage.clear()
      const usual = await hosting(OLD_DAY, other)
      await usual.press('main')
      expect(usual.find('send-on').exists()).toBe(false)
      expect(words(usual.find('go-together'))).toContain('Everyone sees this day')
    }
  })
})

/** A day, and a trip of one's own that has not seen it. */
async function hosting(shared: unknown = null, of: Partial<Trip> = {}, answers: PageOptions['answers'] = {}) {
  localStorage.setItem('odyssey.auth', 'signed-in')
  let trip = makeTrip({ ...of, sharedPlan: shared as null })
  const page = await withList(await openPage(PlannerScreen, { wide: true, answers: {
    ...answers,
    // Asked for with GET, started with POST.
    '/v1/trips': (body: unknown) => (body ? { trip, tripToken: 'pass' } : { trips: [] }),
    // Asked for every five seconds, which is during the test when the computer is busy.
    '/v1/trips/K7M2PQ4T': () => ({ trip }),
    [TRIP_DAY]: ({ title, plan }: { title: string; plan: TripPlan }) => ({ trip: (trip = makeTrip({ sharedPlan: { title, plan, setBy: 'Ana', setAt: '2026-12-23T17:41:00Z' } })) }),
  } }))
  await page.trips.create('A day out, Dec 23')
  await page.press('add', 0)
  await page.press('add', 1)
  await page.press('main')
  return page
}
const TRIP_DAY = '/v1/trips/K7M2PQ4T/plan'
const OLD_DAY = { title: 'A day out, Dec 23', setBy: 'Ana', setAt: '2026-12-23T13:41:00Z', plan: { date: DATE, mode: 'walk', stops: [{ name: ART.name, ...ART.location }] } }

describe('a day the group does not have yet', () => {
  it.each([['the first of the trip', null], ['another than before', OLD_DAY]])('is sent by the one thing that glows, and that is said once: %s', async (_, before) => {
    const page = await hosting(before)
    expect(glowing(page)).toEqual(['Send the new day to the group'])
    await page.press('main')
    expect(words(page.find('message'))).toBe('The group sees this day now.')
    const { body } = page.asked.find((a) => a.what.endsWith(TRIP_DAY))!
    expect(body).toMatchObject({ title: 'A day out, Dec 23', plan: { stops: [{ name: MARITIME.name }, { name: ART.name }] } })
    expect(JSON.stringify(body)).not.toContain(String(SOHO.lat))
    expect(glowing(page)).toEqual(['Share this day'])
  })

  it('waits for the clock there, and says that it is on its way', async () => {
    const page = await hosting(null, {}, { '/v1/context': makeContext({ timeZone: null }) })
    let know!: (answer: unknown) => void
    page.answers['/v1/context'] = new Promise((resolve) => (know = resolve))
    await page.press('main')
    expect([words(page.find('main')), page.find('main').attributes('disabled')]).toEqual(['Sending the new day', ''])
    await page.press('main')
    expect(page.asked.some((a) => a.what.endsWith(TRIP_DAY))).toBe(false)
    know(makeContext({ timeZone: LISBON_ZONE }))
    await page.settle()
    expect(page.asked.filter((a) => a.what.endsWith(TRIP_DAY)).map((a) => a.body)).toMatchObject([{ plan: { timeZone: LISBON_ZONE } }])
    expect(words(page.find('message'))).toBe('The group sees this day now.')
  })

  it('that did not get there says so, and "Try again" sends it', async () => {
    const page = await hosting()
    const answer = page.answers[TRIP_DAY]
    page.answers[TRIP_DAY] = new Error('offline')
    await page.press('main')
    expect(words(page.find('message'))).toContain('offline')
    expect(words(page.find('message'))).not.toContain('The group sees this day now.')
    page.answers[TRIP_DAY] = answer
    await page.press('message-retry')
    expect(glowing(page)).toEqual(['Share this day'])
  })

  it('tryingAgainSendsTheSameDayToTheSameTrip', async () => {
    // Once that day is left, "Try again" would send another one: it goes.
    const page = await hosting()
    page.answers[TRIP_DAY] = new Error('offline')
    await page.press('main')
    expect(page.find('message-retry').exists()).toBe(true)
    page.planner.day = { ...page.planner.day! }
    await page.settle()
    expect(page.find('message').exists()).toBe(false)
  })

  it('of a trip that is over is not said to have been sent', async () => {
    const page = await hosting()
    page.answers[TRIP_DAY] = failure(404, 'trip_not_found')
    await page.press('main')
    expect(page.text()).not.toContain('The group sees this day now.')
  })
})

describe('a link, on a computer', () => {
  it('is copied by the one press, and says so', async () => {
    const copy = vi.fn(async () => {})
    const page = await withSheet({ wide: true }, { copy })
    await page.press('send-link')
    expect(copy).toHaveBeenCalledWith(URL_OF_LINK)
    expect(title(page)).toBe('The link is copied')
    expect(page.find('sent-text').text()).toBe('Paste it into a message. It works until Jan 22.')
    expect((page.find('link').element as HTMLInputElement).value).toBe(URL_OF_LINK)
    expect(glowing(page)).toEqual(['Done'])
    await page.press('sent-next')
    expect(page.find('sheet').exists()).toBe(false)
    await focused('main')
  })

  it('holds the stops and their times, never where the day starts', async () => {
    const page = await withSheet({ wide: true }, { copy: async () => {} })
    await page.press('send-link')
    const { body } = links(page)[0]!
    expect(body).toMatchObject({ title: 'A day out, Dec 23', plan: { date: '2026-12-23', mode: 'walk', stops: [{ name: MARITIME.name, arrive: '12:50' }, { name: ART.name }] } })
    expect(JSON.stringify(body)).not.toContain(String(SOHO.lat))
    expect(JSON.stringify(body)).not.toContain('returnLeg')
  })

  it('that the browser does not copy by itself has a button, and after that the words for doing it by hand', async () => {
    const page = await withSheet({ wide: true }, { copy: async () => { throw new DOMException('no', 'NotAllowedError') } })
    await page.press('send-link')
    expect(title(page)).toBe('Your link is ready')
    expect(glowing(page)).toEqual(['Copy the link'])
    await page.press('sent-next')
    expect(page.find('sent-text').text()).toContain("Your browser doesn't let me copy it.")
    // Selected already.
    await focused('link')
    expect(glowing(page)).toEqual(['Done'])
  })

  it('while it is made: the button says so, stays where it is and asks once', async () => {
    const page = await withSheet({ wide: true, answers: { [LINKS]: NEVER } }, { copy: async () => {} })
    await page.press('send-link')
    await page.press('send-link')
    expect(page.find('send-link').text()).toBe('Making the link')
    expect(page.find('send-link').attributes('aria-disabled')).toBe('true')
    expect(page.find('send-link').attributes('disabled')).toBeUndefined()
    expect(links(page)).toHaveLength(1)
  })

  it('a sheet closed meanwhile does not open again', async () => {
    let arrive!: (value: unknown) => void
    const page = await withSheet({ wide: true, answers: { [LINKS]: new Promise((resolve) => (arrive = resolve)) } }, { copy: async () => {} })
    await page.press('send-link')
    await page.press('close')
    arrive(MADE)
    await page.settle()
    expect(page.find('sheet').exists()).toBe(false)
  })

  it.each([
    ['offline', new Error('offline'), "I couldn't make the link. You seem to be offline."],
    ['too many', failure(429, 'rate_limited', { 'Retry-After': '40' }), "I couldn't make the link. That was a lot of searches in a minute. You can try again in 40 seconds."],
    ['our side', failure(500, 'server_error'), "I couldn't make the link. Something went wrong on our side."],
  ])('that could not be made says why, right there: %s', async (_, answer, said) => {
    const page = await withSheet({ wide: true, answers: { [LINKS]: answer } }, { copy: async () => {} })
    await page.press('send-link')
    expect(page.find('share-wrong').text()).toBe(said)
    // Not under the sheet as well, where nobody can press "Try again".
    expect(page.find('message').exists()).toBe(false)
    expect(glowing(page)).toEqual(['Send a link'])
    page.answers[LINKS] = MADE
    await page.press('send-link')
    expect(title(page)).toBe('The link is copied')
  })
})

describe('a link, on a phone', () => {
  it("goes to the phone's own menu, and the sheet is done", async () => {
    const share = vi.fn(async () => {})
    const page = await withSheet({}, { share })
    await page.press('send-link')
    expect(share).toHaveBeenCalledWith({ title: 'A day out, Dec 23', url: URL_OF_LINK })
    expect(page.find('sheet').exists()).toBe(false)
    expect(words(page.find('message'))).toBe('Anyone with the link can see it until Jan 22.')
    await focused('share')
  })

  it('the menu closed again is a choice: nothing is said, and the link is not made twice', async () => {
    const share = vi.fn(async () => { throw new DOMException('closed', 'AbortError') })
    const page = await withSheet({}, { share })
    await page.press('send-link')
    expect(title(page)).toBe('Share this day')
    expect(page.find('share-wrong').exists()).toBe(false)
    await page.press('send-link')
    expect(share).toHaveBeenCalledTimes(2)
    expect(links(page)).toHaveLength(1)
  })

  it('a menu that comes too late for the browser gets a press of its own', async () => {
    const share = vi.fn(async () => {}).mockRejectedValueOnce(new DOMException('late', 'NotAllowedError'))
    const page = await withSheet({}, { share })
    await page.press('send-link')
    expect(title(page)).toBe('Your link is ready')
    expect(page.find('sent-text').text()).toBe('Now choose who gets it. It works until Jan 22.')
    expect(glowing(page)).toEqual(['Send it'])
    await page.press('sent-next')
    expect(page.find('sheet').exists()).toBe(false)
    expect(words(page.find('message'))).toContain('until Jan 22')
  })

  it('without such a menu it is copied, as on a computer', async () => {
    const page = await withSheet({}, { copy: async () => {} })
    await page.press('send-link')
    expect(title(page)).toBe('The link is copied')
  })
})

describe('a file', () => {
  const file = () => new Response(new Blob(['%PDF']), { headers: { 'Content-Type': 'application/pdf', 'Content-Disposition': 'attachment; filename="odyssey-day-plan-2026-12-23.pdf"' } })

  it('is saved, and says so', async () => {
    const saved: string[] = []
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) { saved.push(this.download) })
    vi.stubGlobal('URL', Object.assign(URL, { createObjectURL: () => 'blob:day', revokeObjectURL: () => {} }))
    const page = await withSheet({ wide: true, answers: { [PDF]: file } })
    await page.press('save-pdf')
    expect(saved).toEqual(['odyssey-day-plan-2026-12-23.pdf'])
    expect(page.find('sheet').exists()).toBe(false)
    expect(words(page.find('message'))).toBe('Your day is saved as a PDF.')
  })

  it('while it is made it says how long that takes', async () => {
    const page = await withSheet({ wide: true, answers: { [PDF]: NEVER } })
    await page.press('save-pdf')
    await page.press('save-pdf')
    expect(page.find('save-pdf').text()).toContain('Making it. This takes a few seconds.')
    expect(page.asked.filter((a) => a.what === `POST ${PDF}`)).toHaveLength(1)
  })

  it('that did not work says so there, or in the strip when the sheet is closed', async () => {
    const page = await withSheet({ wide: true, answers: { [PDF]: new Error('offline') } })
    await page.press('save-pdf')
    expect(page.find('share-wrong').text()).toBe("I couldn't make the PDF. You seem to be offline.")

    let fail!: (err: Error) => void
    page.answers[PDF] = new Promise((_, reject) => (fail = reject))
    await page.press('save-pdf')
    await page.press('close')
    fail(new Error('offline'))
    await page.settle()
    expect(words(page.find('message'))).toContain("I couldn't make the PDF.")
    expect(page.find('message-retry').exists()).toBe(true)
  })
})

it('what is not worked out yet is not sent: the change made a moment ago would be missing', async () => {
  const page = await withSheet({ wide: true })
  await page.press('close')
  await page.press('stop-open', 0)
  await page.press('stay-longer')
  await page.press('main')
  expect(page.find('send-link').text()).toBe('Working out the new times')
  for (const test of ['send-link', 'go-together', 'save-pdf']) {
    expect(page.find(test).attributes('aria-disabled')).toBe('true')
    await page.press(test)
  }
  expect(page.planner.sheet).toBe('share')
  expect(page.asked.filter((a) => [`POST ${LINKS}`, `POST ${PDF}`].includes(a.what))).toEqual([])
})
