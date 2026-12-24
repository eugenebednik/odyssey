import { describe, expect, it, vi } from 'vitest'
import PlannerScreen from '~/components/PlannerScreen.vue'
import { EDIT_WAIT_MS, SLOW_MS } from '~/lib/planner'
import type { PlanRequest, Venue } from '~/types/api'
import { answerPlan, ART, DESIGN, KITCHEN, makeHours, MARITIME, MUSEUMS, SOHO } from '../fixtures'
import { focused, glowing, NEVER, openPage, withList, words, type Page, type PageOptions } from './page'

const PLANS = '/v1/plans'
/** Everything on the list picked, and the day of it: ten minutes between two places, an hour in each. */
async function withDay(options: PageOptions = {}, venues: Venue[] = MUSEUMS) {
  const page = await withList(await openPage(PlannerScreen, options), venues)
  // In the order given: the list has its own, by what is open.
  for (const venue of venues) await page.press('add', page.planner.rows.findIndex((row) => row.venue.id === venue.id))
  await page.press('main')
  return page
}
const stops = (page: Page) => page.view.findAll('[data-test="stop"]')
const names = (page: Page) => stops(page).map((stop) => stop.get('b').text())
const times = (page: Page) => page.view.findAll('[data-test="stop-time"]').map(words)
const plans = (page: Page) => page.asked.filter((a) => a.what === `POST ${PLANS}`).map((a) => a.body as PlanRequest)
/** Changes made one after another are sent as one. */
async function sent(page: Page) {
  await new Promise((resolve) => setTimeout(resolve, EDIT_WAIT_MS + 20))
  await page.settle()
}
/** Which stop has the focus: every stop's own button has the same `data-test`. */
const focusedStop = () => document.activeElement?.closest<HTMLElement>('[data-stop]')?.dataset.stop
const isDim = (page: Page, test: string) => page.find(test).attributes('aria-disabled') === 'true'

describe('the day', () => {
  it('is one line, from leaving to being back', async () => {
    const page = await withDay()
    await focused('Your day')
    expect(words(page.find('day-when'))).toBe('Wed, Dec 23, 12:40 – 4:20 PM')
    expect(words(page.find('day-summary'))).toBe('3 stops, 40 min walking. 46°F, dark from 4:32 PM.')
    expect(words(page.find('leave'))).toBe('Leave SoHo at 12:40 PM')
    expect(names(page)).toEqual(MUSEUMS.map((venue) => venue.name))
    expect(times(page)).toEqual(['12:50 – 1:50 PM', '2 – 3 PM', '3:10 – 4:10 PM'])
    expect(words(page.find('stop-stay'))).toBe('1 h here, open until 5 PM')
    expect(words(page.find('back'))).toBe('Back in SoHo at 4:20 PM')
    expect(page.view.findAll('[data-test="leg"]').map((leg) => words(leg.get('span')))).toEqual(Array(4).fill('10 min walk, 0.5 mi'))
    expect(words(page.find('announcement'))).toBe('Your day is ready. 3 stops, back at 4:20 PM.')
  })

  it('on a phone the next stop glows, and its directions are there once', async () => {
    const page = await withDay()
    expect(glowing(page)).toEqual([`Directions to stop 1${MARITIME.name}`])
    expect(page.find('main').attributes()).toMatchObject({ target: '_blank', rel: 'noopener noreferrer' })
    expect(page.view.findAll('[data-test="leg-directions"]').map(words)).toEqual([`Directions to ${ART.name}`, `Directions to ${DESIGN.name}`, 'Directions to the start'])
    expect(page.find('share').exists()).toBe(true)
  })

  it('on a computer it is there to be shared, by one button', async () => {
    const page = await withDay({ wide: true })
    expect(glowing(page)).toEqual(['Share this day'])
    expect(page.find('share').exists()).toBe(false)
    expect(page.view.findAll('[data-test="leg-directions"]')).toHaveLength(4)
  })

  it('directions of a part start where the part before it ended', async () => {
    const page = await withDay()
    const [toArt, , home] = page.view.findAll('[data-test="leg-directions"]').map((link) => new URL(link.attributes('href')!).searchParams)
    expect(toArt!.get('origin')).toContain(String(MARITIME.location.lat))
    expect(toArt!.get('destination')).toContain(String(ART.location.lat))
    expect(home!.get('origin')).toContain(String(DESIGN.location.lat))
    expect(home!.get('destination')).toContain(String(SOHO.lat))
    expect(home!.get('travelmode')).toBe('walking')
  })

  it('says why it starts later than asked', async () => {
    const page = await withDay({}, [KITCHEN, { ...DESIGN, hours: makeHours([{ open: '11:00', close: '23:00' }]) }])
    expect(words(page.find('leave'))).toBe('Leave SoHo at 4:50 PM')
    expect(words(page.find('leave-note'))).toBe('No need to go sooner: it opens at 5 PM.')
  })

  it('while it is worked out for the first time, it says so with the names', async () => {
    const page = await withList(await openPage(PlannerScreen, { answers: { [PLANS]: NEVER } }))
    await page.press('add', 0)
    await page.press('add', 1)
    await page.press('main')
    await focused('Putting your 2 places in order')
    expect(page.find('day-waiting').text()).toBe("Checking the way between them, and when they're open.")
    expect(page.find('names').findAll('li').map(words)).toEqual([MARITIME.name, ART.name])
    expect(words(page.find('main'))).toBe('Stop')
    expect(glowing(page)).toEqual([])
    await page.press('main')
    expect(page.planner.screen).toBe('pick')
  })

  it('the focus stays on the heading when the day is there', async () => {
    let answer!: (value: unknown) => void
    const page = await withList(await openPage(PlannerScreen))
    page.answers[PLANS] = (body: PlanRequest) => new Promise((resolve) => (answer = () => resolve(answerPlan(body))))
    await page.press('add', 0)
    await page.press('add', 1)
    await page.press('main')
    await focused('Putting your 2 places in order')
    answer(null)
    await page.settle()
    await focused('Your day')
  })
})

describe('changing a stop', () => {
  it('opens where it stands, one at a time, and "Done" closes it', async () => {
    const page = await withDay()
    await page.press('stop-open', 1)
    expect(stops(page)[1]!.get('[data-test="stop-edit"]').text()).toContain(`About ${ART.name}.`)
    expect(page.view.findAll('[data-test="stop-open"]').map((el) => el.attributes('aria-expanded'))).toEqual(['false', 'true', 'false'])
    expect(words(stops(page)[1]!.get('.ody-stop-change'))).toBe('. Done')
    expect(focusedStop()).toBe(ART.id)
    await page.press('stop-open', 2)
    expect(page.view.findAll('[data-test="stop-edit"]')).toHaveLength(1)
    await page.press('stop-open', 2)
    expect(page.find('stop-edit').exists()).toBe(false)
    expect(focusedStop()).toBe(DESIGN.id)
    // The one thing to do next is the same all the while.
    expect(glowing(page)).toHaveLength(1)
  })

  it('Back and Escape close it, with the focus on it', async () => {
    const page = await withDay()
    await page.press('stop-open', 1)
    await page.back()
    expect(page.find('stop-edit').exists()).toBe(false)
    expect(page.planner.screen).toBe('day')
    await vi.waitFor(() => expect(focusedStop()).toBe(ART.id))
    await page.press('stop-open', 0)
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', cancelable: true }))
    await page.settle()
    expect(page.find('stop-edit').exists()).toBe(false)
  })

  it('longer and shorter: seen at once, the times it moves are dim until they are known', async () => {
    const page = await withDay()
    await page.press('stop-open', 1)
    await page.press('stay-longer')
    await page.press('stay-longer')
    expect(words(page.find('stop-edit').get('.ody-stay'))).toBe('Stay 1 h 30 min')
    expect(page.view.findAll('[data-test="stop-time"]').map((el) => el.classes().includes('is-dim'))).toEqual([false, true, true])
    expect(page.find('back').get('b').classes()).toContain('is-dim')
    await sent(page)
    // Two presses, one question.
    expect(plans(page)).toHaveLength(2)
    expect(plans(page)[1]).toMatchObject({ keepOrder: true, stops: [{ id: MARITIME.id }, { id: ART.id, dwellMinutes: 90 }, { id: DESIGN.id }] })
    expect(times(page)).toEqual(['12:50 – 1:50 PM', '2 – 3:30 PM', '3:40 – 4:40 PM'])
    expect(page.view.find('.is-dim').exists()).toBe(false)
    expect(words(page.find('message'))).toContain(`1 h 30 min at ${ART.name}. Back at 4:50 PM.`)
  })

  it('a stay that closing time cuts short cannot be longer, and the button keeps the focus', async () => {
    const page = await withDay({}, [{ ...ART, hours: makeHours([{ open: '10:00', close: '13:30' }]) }, DESIGN])
    await page.press('stop-open', 0)
    expect(isDim(page, 'stay-longer')).toBe(true)
    expect(page.find('stay-longer').attributes('disabled')).toBeUndefined()
    await page.press('stay-longer')
    await sent(page)
    expect(plans(page)).toHaveLength(1)
  })

  it('earlier and later, with the focus on the button that was pressed', async () => {
    const page = await withDay()
    await page.press('stop-open', 1)
    await page.press('earlier')
    expect(names(page)).toEqual([ART.name, MARITIME.name, DESIGN.name])
    await focused('earlier')
    expect(isDim(page, 'earlier')).toBe(true)
    expect(isDim(page, 'later')).toBe(false)
    // Two that have just become neighbours: nobody has measured the way yet.
    expect(page.find('line').text()).toContain('Checking the way')
    await sent(page)
    expect(page.find('line').text()).not.toContain('Checking the way')
    expect(words(page.find('message'))).toContain(`${ART.name} is now stop 1.`)
    await page.press('later')
    await page.press('later')
    await focused('later')
    expect(isDim(page, 'later')).toBe(true)
    expect(names(page)).toEqual([MARITIME.name, DESIGN.name, ART.name])
  })

  it('removed: the next one has the focus, and Undo brings it back as it was', async () => {
    const page = await withDay()
    await page.press('stop-open', 1)
    await page.press('stop-remove')
    expect(names(page)).toEqual([MARITIME.name, DESIGN.name])
    await vi.waitFor(() => expect(focusedStop()).toBe(DESIGN.id))
    await sent(page)
    expect(words(page.find('message'))).toContain(`${ART.name} removed. Back at 3:10 PM.`)
    await page.press('undo')
    expect(names(page)).toEqual([MARITIME.name, ART.name, DESIGN.name])
    expect(times(page)[1]).toBe('2 – 3 PM')
    await vi.waitFor(() => expect(focusedStop()).toBe(ART.id))
  })

  it('the last one that is removed leads to the places, and can be brought back', async () => {
    const page = await withDay({}, [ART, DESIGN])
    await page.press('stop-open', 0)
    await page.press('stop-remove')
    await sent(page)
    await page.press('stop-open', 0)
    await page.press('stop-remove')
    await page.settle()
    expect(page.planner.screen).not.toBe('day')
    expect(words(page.find('message'))).toContain('Your day is empty.')
    await page.press('undo')
    expect(page.planner.screen).toBe('day')
    expect(names(page)).toEqual([DESIGN.name])
  })

  it('a change that did not work is taken back in words, and "Try again" makes it', async () => {
    const page = await withDay()
    page.answers[PLANS] = new Error('offline')
    await page.press('stop-open', 1)
    await page.press('stay-longer')
    await sent(page)
    expect(words(page.find('message'))).toContain("That change didn't work. Your day is as it was.")
    expect(times(page)[1]).toBe('2 – 3 PM')
    delete page.answers[PLANS]
    await page.press('message-retry')
    // The button has gone with the message.
    await vi.waitFor(() => expect(focusedStop()).toBe(ART.id))
    await sent(page)
    expect(times(page)[1]).toBe('2 – 3:15 PM')
  })
})

describe('what is in the way of a stop', () => {
  const late: Venue = { ...ART, hours: makeHours([{ open: '10:00', close: '13:45' }]) }

  it('is said, with the one press that puts it right', async () => {
    const page = await withDay({}, [MARITIME, late, DESIGN])
    expect(page.find('stop-warning').get('p').text()).toBe('Likely closed when you get there.')
    expect(page.find('stop-fix').text()).toBe('Go here first')
    await page.press('stop-fix')
    expect(names(page)).toEqual([ART.name, MARITIME.name, DESIGN.name])
    await vi.waitFor(() => expect(focusedStop()).toBe(ART.id))
    await sent(page)
    expect(page.find('stop-warning').exists()).toBe(false)
  })

  it('a visit that is cut short needs nothing put right', async () => {
    const warning = 'Closes at 3:00 PM, only 15 min after you get there.'
    const page = await withDay({ answers: { [PLANS]: (body: PlanRequest) => {
      const answer = answerPlan(body)
      return { ...answer, stops: answer.stops.map((stop) => (stop.id === ART.id ? { ...stop, warning } : stop)) }
    } } })
    // The server's own sentence, as it was sent.
    expect(page.find('stop-warning').get('p').text()).toBe(warning)
    expect(page.find('stop-fix').exists()).toBe(false)
  })

  it('a place that is closed all day can be taken out; opened, "Remove" is there once', async () => {
    const page = await withDay()
    // Closed today, though it said otherwise when it was picked.
    const shut = { ...ART, hours: makeHours([]) }
    page.planner.picks = page.planner.picks.map((venue) => (venue.id === ART.id ? shut : venue))
    page.answers[PLANS] = (body: PlanRequest) => {
      const answer = answerPlan(body)
      return { ...answer, stops: answer.stops.map((stop) => (stop.id === ART.id ? { ...stop, warning: 'Closed today.' } : stop)) }
    }
    await page.press('cell-mode')
    await page.press('mode-drive')
    expect(page.find('stop-fix').text()).toBe('Remove it')
    await page.press('stop-open', names(page).indexOf(ART.name))
    expect(page.find('stop-fix').exists()).toBe(false)
    await page.press('stop-open', names(page).indexOf(ART.name))
    await page.press('stop-fix')
    expect(names(page)).toEqual([MARITIME.name, DESIGN.name])
    await vi.waitFor(() => expect(focusedStop()).toBe(DESIGN.id))
  })

  it('with every place closed, another time is what helps', async () => {
    const page = await withDay()
    await page.press('cell-when')
    page.planner.setWhen({ kind: 'at', local: '2026-12-24T21:00' })
    await page.settle()
    expect(page.view.findAll('[data-test="stop-fix"]').map((el) => el.text())).toEqual(Array(3).fill('Choose another time'))
    await page.press('stop-fix')
    expect(page.find('sheet').get('h2').text()).toBe('When do you want to go?')
  })
})

describe('a day that is worked out again', () => {
  async function byCar(answer: unknown) {
    const page = await withDay()
    page.answers[PLANS] = answer
    await page.press('cell-mode')
    await page.press('mode-drive')
    return page
  }

  it('is still the old one, says so, and nothing in it can be pressed', async () => {
    const page = await byCar(NEVER)
    expect(page.find('day-old').text()).toBe('Working out the new times. This is still the old day.')
    expect(page.find('line').attributes('inert')).toBeDefined()
    expect(names(page)).toHaveLength(3)
    expect(page.find('share').exists()).toBe(false)
    expect(words(page.find('main'))).toBe('Stop')
  })

  it('"Stop" leaves the day as it was, with the focus on what takes its place', async () => {
    const page = await byCar(NEVER)
    ;(page.find('main').element as HTMLElement).focus()
    await page.press('main')
    expect(words(page.find('message'))).toBe('Nothing changed.')
    expect(page.find('cell-mode').text()).toBe('Getting around: On foot')
    expect(words(page.find('main'))).toContain('Directions to stop 1')
    await focused('main')
  })

  it('that takes long says how long it can take', async () => {
    const page = await withDay()
    page.answers[PLANS] = NEVER
    vi.useFakeTimers({ now: new Date(), toFake: ['Date', 'setTimeout'] })
    page.planner.setDayMode('drive')
    vi.advanceTimersByTime(SLOW_MS)
    vi.useFakeTimers({ now: new Date(), toFake: ['Date'] })
    await page.settle()
    expect(page.find('day-old').text()).toBe('Still working it out. This can take up to 20 seconds.')
  })

  it('that failed is the old one still, with all its buttons and one way on', async () => {
    const page = await byCar(new Error('offline'))
    expect(page.find('problem').exists()).toBe(false)
    expect(words(page.find('message'))).toBe("That change didn't work. You seem to be offline. Your day is as it was.Try again")
    expect(page.find('cell-mode').text()).toBe('Getting around: On foot')
    expect(names(page)).toHaveLength(3)
    expect(page.find('share').exists()).toBe(true)
    expect(glowing(page)).toEqual(['Directions to stop 1Maritime Museum'])
    delete page.answers[PLANS]
    await page.press('message-retry')
    expect(plans(page).at(-1)).toMatchObject({ mode: 'drive' })
    expect(words(page.find('leg'))).toContain('10 min drive')
  })

  it('that failed for other places is not the day that was asked for, and says so', async () => {
    const page = await withDay()
    await page.press('step-2')
    await page.press('add', 0)
    page.answers[PLANS] = new Error('offline')
    await page.press('main')
    expect(page.find('problem').get('h2').text()).toBe("I couldn't plan your day.")
    expect(page.find('problem').get('p').text()).toBe('You seem to be offline. This is still the old day.')
    expect(page.find('day-old').exists()).toBe(false)
    expect(names(page)).toHaveLength(3)
    expect(glowing(page)).toEqual(['Try again'])
    delete page.answers[PLANS]
    await page.press('main')
    expect(page.find('problem').exists()).toBe(false)
    expect(names(page)).toHaveLength(2)
  })
})

describe('as the day goes on', () => {
  async function at(time: string, page: Page) {
    vi.setSystemTime(new Date(`2026-12-23T${time}:00-05:00`))
    page.planner.tick()
    await page.settle()
  }

  it('leads to the stop that comes next, and home after the last one', async () => {
    const page = await withDay()
    await at('15:05', page)
    expect(words(page.find('main'))).toBe(`Directions to stop 3${DESIGN.name}`)
    await at('16:15', page)
    expect(words(page.find('main'))).toBe('Directions back to SoHo')
    expect(page.view.findAll('[data-test="leg-directions"]')).toHaveLength(3)
  })

  it('a day that nobody has set off for can start from now', async () => {
    const page = await withDay()
    expect(page.find('day-late').exists()).toBe(false)
    await at('13:10', page)
    expect(words(page.find('day-late'))).toBe('This day was to start at 12:40 PM. Start from now')
    ;(page.find('start-now').element as HTMLElement).focus()
    await page.press('start-now')
    expect(words(page.find('leave'))).toBe('Leave SoHo at 1:10 PM')
    expect(page.find('day-late').exists()).toBe(false)
    await focused('Your day')
  })
})

describe('kept in this browser', () => {
  it('says until when, and is there again after a reload', async () => {
    const page = await withDay()
    expect(words(page.find('kept'))).toBe('Kept in this browser until Dec 24. Clear my day')
    const kept = { ...localStorage }
    const again = await openPage(PlannerScreen)
    expect(again.planner.screen).toBe('day')
    expect(names(again)).toEqual(MUSEUMS.map((venue) => venue.name))
    expect(plans(again)).toHaveLength(0)
    expect({ ...localStorage }).toEqual(kept)
  })

  it('"Clear my day" clears it here too, and can be undone', async () => {
    const page = await withDay()
    await page.press('clear-day')
    expect(page.planner.screen).toBe('say')
    expect(JSON.stringify({ ...localStorage })).not.toContain(ART.name)
    expect(words(page.find('message'))).toContain('Your day is cleared.')
    await page.press('undo')
    expect(names(page)).toHaveLength(3)
    expect(JSON.stringify({ ...localStorage })).toContain(ART.name)
  })

  it('another place comes from the list, or from step 1 when there is none', async () => {
    const page = await withDay()
    await page.press('add-place')
    expect(page.planner.screen).toBe('pick')
    const again = await openPage(PlannerScreen)
    await again.press('add-place')
    expect(again.view.get('h1').text()).toBe('What else do you feel like?')
  })
})
