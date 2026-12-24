import { describe, expect, it } from 'vitest'
import PlannerScreen from '~/components/PlannerScreen.vue'
import { ART, DATE, DESIGN, KITCHEN, LISBON, makeContext, makeHours, makeResponse, makeVenue, MARITIME, MARKET, MUSEUMS, onDates, PARK } from '../fixtures'
import { failure, focused, glowing, NEVER, openPage, say, withList, words } from './page'

const rows = (page: Awaited<ReturnType<typeof openPage>>) => page.view.findAll('[data-test="rows"] [data-test="row"]')
const searches = (page: Awaited<ReturnType<typeof openPage>>) => page.asked.filter((a) => a.what === 'POST /v1/venues/search')
const nameOf = (row: ReturnType<typeof rows>[number]) => row.get('.ody-row-name').text()

describe('the list', () => {
  it('says how many, where, and what to do with them', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await focused('3 places near SoHo')
    expect(words(page.find('announcement'))).toBe('3 places found. Pick the places you like.')
    expect(page.find('hint').text()).toBe('Add 2 or more places to plan your day.')
    expect(page.view.get('.ody-else h2').text()).toBe('Something else too?')
    // With nothing picked there is nothing that could stay.
    expect(page.view.find('.ody-else p').exists()).toBe(false)
    await page.press('add')
    expect(page.view.get('.ody-else p').text()).toBe('Your place stays in your day.')
    // Not the one that was just looked for.
    expect(page.view.findAll('.ody-else [data-test="idea"]').map((el) => el.text())).toEqual(['Food', 'A bike ride', 'Just explore'])
  })

  it('a row says what it is, whether it is open then and how far it is', async () => {
    const page = await withList(await openPage(PlannerScreen), [ART])
    expect(words(rows(page)[0]!.get('[data-test="row-open"]'))).toBe('1City Museum of Art . Open until 6 PM. 11 min walk · Art museum')
    expect(rows(page)[0]!.get('[data-test="add"]').attributes('aria-label')).toBe(`Add: ${ART.name}`)
  })

  it('has "Add" for one that opens later or whose hours nobody knows, not for one that is closed', async () => {
    const closed = { ...DESIGN, hours: makeHours([]) }
    const page = await withList(await openPage(PlannerScreen), [closed, KITCHEN, PARK])
    const known = Object.fromEntries(rows(page).map((row) => [nameOf(row), row.find('[data-test="add"]').exists()]))
    expect(known).toEqual({ [KITCHEN.name]: true, [PARK.name]: true, [closed.name]: false })
    expect(nameOf(rows(page).at(-1)!)).toBe(closed.name)
    expect(rows(page).at(-1)!.text()).toContain('Closed today')
    expect(page.text()).toContain('Hours unknown')
  })

  it('a tap opens a row where it stands, one at a time, with all one needs to decide', async () => {
    const known = { ...ART, blurb: 'The city collection.', knownFor: 'The blue room', tryThis: [{ name: 'Flan', source: 'reviews' as const }], rating: 4.8, ratingCount: 5210, priceLevel: 2, websiteUrl: 'https://art.example' }
    const page = await withList(await openPage(PlannerScreen), [known, DESIGN])
    await page.press('row-open', 0)
    const more = page.find('row-more').text()
    for (const part of ['The city collection.', 'Known for: The blue room', 'Try: Flan (praised in reviews)', '★ 4.8 from 5,210 reviews · medium prices', 'away']) expect(more).toContain(part)
    expect(more).not.toMatch(/[$€]/)
    expect(page.find('row-directions').attributes()).toMatchObject({ target: '_blank', rel: 'noopener noreferrer' })
    expect(page.find('row-website').attributes('href')).toBe('https://art.example')
    expect(glowing(page)).toEqual(['Add'])

    await page.press('row-open', 1)
    expect(page.view.findAll('[data-test="row-more"]')).toHaveLength(1)
    expect(rows(page)[1]!.get('[data-test="row-open"]').attributes('aria-expanded')).toBe('true')
  })

  it('what a place says is its website is a link only when it is one', async () => {
    const page = await withList(await openPage(PlannerScreen), [{ ...ART, websiteUrl: 'javascript:alert(1)' }])
    await page.press('row-open')
    expect(page.find('row-website').exists()).toBe(false)
  })

  it('adding and taking out again is on the row and in the bar, without a question', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('add', 0)
    expect(page.view.findAll('[data-test="add"]')[0]!.attributes()).toMatchObject({ 'aria-pressed': 'true', 'aria-label': `Added: ${page.planner.rows[0]!.venue.name}` })
    expect(page.find('hint').text()).toBe('1 place added. Add 1 more to plan your day.')
    await page.press('add', 1)
    expect(page.find('main').text()).toBe('Plan my day · 2 places')
    await page.press('add', 0)
    await page.press('add', 1)
    expect(page.find('hint').text()).toBe('Add 2 or more places to plan your day.')
    expect(page.find('message').exists()).toBe(false)
  })

  it('a ninth place does not fit into a day', async () => {
    const many = Array.from({ length: 9 }, (_, i) => ({ ...ART, id: `mock-${i}`, name: `Museum ${i}` }))
    const page = await withList(await openPage(PlannerScreen), many)
    for (let i = 0; i < 9; i++) await page.press('add', i)
    expect(page.find('message').text()).toBe('A day holds 8 places. Take one out first.')
    expect(page.find('main').text()).toBe('Plan my day · 8 places')
  })

  it('a ninth place has a way to the others when they are not on screen', async () => {
    const page = await withList(await openPage(PlannerScreen), Array.from({ length: 8 }, (_, i) => makeVenue({ id: `v${i}`, name: `Place ${i}` })))
    for (let i = 0; i < 8; i++) await page.press('add', i)
    await page.press('step-1')
    page.answers['/v1/venues/search'] = makeResponse([ART])
    await say(page, 'art')
    await page.press('add')
    expect(words(page.find('message'))).toContain('Show my places')
    await page.press('message-action')
    expect(page.find('earlier').attributes('aria-expanded')).toBe('true')
    await focused('earlier')
  })

  it('a double tap on "Plan my day" plans, and does not stop at once', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('add', 0)
    await page.press('add', 1)
    page.answers['/v1/plans'] = NEVER
    await page.press('main')
    expect(words(page.find('main'))).toBe('Stop')
    // The second half of it, before anybody could have read the new word.
    await page.find('main').trigger('click')
    await page.settle()
    expect(page.planner.screen).toBe('day')
    expect(words(page.find('main'))).toBe('Stop')
    await page.press('main')
    expect(words(page.find('message'))).toContain('Stopped. Your 2 places are still here.')
  })

  it('after "Add" the bar hears at once', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('add', 0)
    await page.press('add', 1)
    await page.press('main')
    await page.press('step-2')
    expect(words(page.find('main'))).toBe('Back to my day')
    await page.press('add', 2)
    expect(words(page.find('main'))).toBe('Update my day · 3 places')
    // No moment later, as somebody quick would.
    await page.find('main').trigger('click')
    await page.settle()
    expect(page.planner.screen).toBe('day')
    expect(page.planner.stopRows).toHaveLength(3)
  })

  it('a pin opens the row of its place', async () => {
    const page = await withList(await openPage(PlannerScreen))
    const { id, name } = page.planner.rows[1]!.venue
    await page.view.get(`[data-pin="${id}"]`).trigger('click')
    await page.settle()
    expect(rows(page)[1]!.find('[data-test="row-more"]').exists()).toBe(true)
    expect(document.activeElement?.closest('[data-row]')?.getAttribute('data-row')).toBe(id)
    expect(document.activeElement?.textContent).toContain(name)
  })

  it('in another time zone it says what time it is there', async () => {
    const page = await openPage(PlannerScreen)
    page.answers['/v1/venues/search'] = makeResponse([MARKET])
    page.answers['/v1/context'] = makeContext({ timeZone: 'Europe/Lisbon' })
    page.planner.setPlace(LISBON)
    await page.settle()
    await say(page, 'museums')
    expect(words(page.find('line'))).toBe("It's 5:40 PM there now. Planning ahead? Choose a day")
    await page.press('choose-day')
    expect(words(page.find('zone'))).toBe("Times are Alfama time. It's 5:40 PM there now.")
  })
})

describe('closed at that time', () => {
  const shut = (id: string, name: string) => makeVenue({ id, name, hours: onDates(makeHours(), { [DATE]: [] }) })

  it('all of them: the way out is the one thing to press', async () => {
    const page = await withList(await openPage(PlannerScreen), [shut('a', 'A'), shut('b', 'B')])
    expect(page.find('add').exists()).toBe(false)
    expect(page.text()).toContain('These places are closed now.')
    expect(glowing(page)).toEqual(["See what's open tomorrow, 10\u202fAM".replace(/\s/g, ' ')])
    await page.press('main')
    expect(searches(page)).toHaveLength(1)
    expect(page.view.findAll('[data-test="add"]')).toHaveLength(2)
    expect(words(page.find('cell-when'))).toContain('Tomorrow, 10')
    await focused(page.view.get('h1').text())
  })

  it('some of what was picked: said before anything is planned, with the way to another time', async () => {
    const page = await withList(await openPage(PlannerScreen))
    expect(page.find('closed-picks').exists()).toBe(false)
    await page.press('add', 0)
    await page.press('add', 1)
    page.planner.setWhen({ kind: 'at', local: `${DATE}T21:00` })
    await page.settle()
    expect(words(page.find('closed-picks'))).toBe('Your 2 places are closed then. Choose another time')
    await page.press('another-time')
    expect(page.planner.sheet).toBe('when')
  })
})

it('that some are closed then stands above the places from another list', async () => {
  const page = await withList(await openPage(PlannerScreen))
  await page.press('add', 0)
  page.answers['/v1/venues/search'] = makeResponse([MARKET, KITCHEN])
  await say(page, 'lunch')
  page.planner.setWhen({ kind: 'at', local: `${DATE}T21:00` })
  await page.settle()
  const [closed, earlier] = [page.find('closed-picks').element, page.find('earlier').element]
  expect(closed.compareDocumentPosition(earlier) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
})

describe('looking for something', () => {
  it('the first time: what is looked for, grey rows, and a way to stop', async () => {
    const page = await openPage(PlannerScreen, { answers: { '/v1/venues/search': NEVER } })
    page.planner.setPlace(LISBON)
    await page.settle()
    await say(page, 'museums')
    await focused('Looking near Alfama')
    expect(words(page.find('line'))).toBe('Finding places for "museums", then checking their hours.')
    expect(page.view.findAll('.ody-bone')).toHaveLength(3)
    expect(page.find('radar').exists()).toBe(true)
    await page.press('main')
    expect(page.planner.screen).toBe('say')
    expect((page.find('words').element as HTMLInputElement).value).toBe('museums')
  })

  it('later: the old list stays, but cannot be pressed, until there is a new one', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('add', 0)
    await page.press('add', 1)
    page.answers['/v1/venues/search'] = NEVER
    await say(page, 'lunch')
    expect(page.view.get('h1').text()).toBe('Looking for "lunch"')
    expect(words(page.find('line'))).toBe('Your 2 places stay. The old list stays until the new one is here.')
    expect(page.find('rows').attributes('inert')).toBeDefined()
    await page.press('main') // Stop
    expect(page.view.get('h1').text()).toBe('3 places near SoHo')
    expect((page.find('words').element as HTMLInputElement).value).toBe('museums')
  })

  it('what was picked in another list is one line, with the rows behind it', async () => {
    const page = await withList(await openPage(PlannerScreen))
    const [first, second] = page.planner.rows.map((row) => row.venue.name)
    await page.press('add', 0)
    page.answers['/v1/venues/search'] = makeResponse([MARKET, KITCHEN])
    await say(page, 'lunch')
    expect(page.find('earlier').text()).toContain(`${first} is in your day`)
    await page.back()
    await page.press('add', 1)
    await say(page, 'lunch')
    expect(page.find('earlier').text()).toContain('2 earlier places are in your day')
    await page.press('earlier')
    expect(page.view.findAll('.ody-earlier [data-test="row"]').map(nameOf)).toEqual([first, second])
    expect(page.find('earlier').text()).toContain('Hide')
  })
})

describe('nothing, or a failure', () => {
  it('nothing found: the next distance is one tap away', async () => {
    const page = await openPage(PlannerScreen, { answers: { '/v1/venues/search': makeResponse([]) } })
    page.planner.setPlace(LISBON)
    await page.settle()
    await say(page, 'pottery class')
    expect(page.view.get('h1').text()).toBe('Nothing for "pottery class" within a 30 min walk')
    expect(words(page.find('line'))).toBe('It may be further away.')
    page.answers['/v1/venues/search'] = makeResponse([MARITIME])
    await page.press('main')
    expect(page.find('cell-reach').text()).toBe('How far: 45 min walk')
    expect(page.view.get('h1').text()).toBe('1 place near Alfama')
  })

  it('nothing anywhere: it says what else to try, and there is no dead button', async () => {
    const page = await openPage(PlannerScreen, { answers: { '/v1/venues/search': makeResponse([]) } })
    page.planner.setPlace(LISBON)
    page.planner.setReach({ mode: 'drive', minutes: 60 })
    await page.settle()
    await say(page, 'pottery class')
    expect(words(page.find('line'))).toBe('Try other words above, or another place.')
    expect(page.find('main').exists()).toBe(false)
    expect(page.find('hint').exists()).toBe(false)
  })

  it('failed over a list: what failed, why, and that nothing is lost', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('add', 0)
    await page.press('add', 1)
    page.answers['/v1/venues/search'] = new Error('offline')
    await say(page, 'coffee')
    await focused('I couldn\'t look for "coffee"')
    expect(words(page.find('line'))).toBe('You seem to be offline. The places below are from "museums", and your 2 places are safe.')
    expect(rows(page)).toHaveLength(MUSEUMS.length)
    expect(glowing(page)).toEqual(['Try again'])
    page.answers['/v1/venues/search'] = makeResponse([MARKET])
    await page.press('retry')
    expect(page.view.get('h1').text()).toBe('1 place near SoHo')
  })

  it('failed with nothing to fall back on: the words are still there', async () => {
    const page = await openPage(PlannerScreen, { answers: { '/v1/venues/search': failure(502, 'upstream_failed') } })
    page.planner.setPlace(LISBON)
    await page.settle()
    await say(page, 'museums')
    expect(page.view.get('h1').text()).toBe("I couldn't look for that")
    expect(words(page.find('line'))).toBe('Something went wrong on our side. Your words are still here.')
    expect(page.find('main').text()).toBe('Try again')
    expect((page.find('words').element as HTMLInputElement).value).toBe('museums')
  })

  it('too many searches: when it can be tried again, and not before', async () => {
    const page = await withList(await openPage(PlannerScreen))
    page.answers['/v1/venues/search'] = failure(429, 'rate_limited', { 'Retry-After': '20' })
    await say(page, 'lunch')
    expect(words(page.find('line'))).toContain('That was a lot of searches in a minute. You can try again in 20 seconds.')
    expect(page.find('retry').text()).toBe('Try again in 20 s')
    expect(page.find('retry').attributes('disabled')).toBeDefined()
  })
})
