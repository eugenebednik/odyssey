import { describe, expect, it } from 'vitest'
import PlannerScreen from '~/components/PlannerScreen.vue'
import { LISBON } from '../fixtures'
import { focused, openPage, say, withList, words, type Page } from './page'

const open = async (cell: string, options = {}) => {
  const page = await withList(await openPage(PlannerScreen, options))
  await page.press(cell)
  return page
}
const options = (page: Page) => page.view.findAll('.ody-option').map(words)
const searches = (page: Page) => page.asked.filter((a) => a.what === 'POST /v1/venues/search')

describe('every sheet', () => {
  it('has its title read out, keeps the page under it out of reach, and gives the focus back', async () => {
    const page = await open('cell-when')
    const sheet = page.find('sheet')
    expect(sheet.attributes()).toMatchObject({ 'role': 'dialog', 'aria-modal': 'true', 'aria-labelledby': sheet.get('h2').attributes('id') })
    await focused('When do you want to go?')
    expect(page.view.get('.ody-column').attributes('inert')).toBeDefined()
    expect(page.find('map').attributes('inert')).toBeDefined()
    await page.press('close')
    expect(page.find('sheet').exists()).toBe(false)
    expect(page.view.get('.ody-column').attributes('inert')).toBeUndefined()
    await focused('cell-when')
  })

  it.each<[string, (page: Page) => Promise<unknown>]>([
    ['the cross', (page) => page.press('close')],
    ['a press outside', (page) => page.press('layer')],
    ['Escape', async (page) => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', cancelable: true })); await page.settle() }],
    ['Back', (page) => page.back()],
  ])('closes with %s, and Back then leads to where it was before', async (_, close) => {
    const page = await open('cell-reach')
    await close(page)
    expect(page.find('sheet').exists()).toBe(false)
    expect(page.planner.screen).toBe('pick')
    await page.back()
    expect(page.planner.screen).toBe('say')
  })

  it('a press inside does not close it', async () => {
    const page = await open('cell-reach')
    await page.view.get('.ody-sheet-body').trigger('click')
    expect(page.find('sheet').exists()).toBe(true)
  })
})

describe('when', () => {
  it('three answers of one tap, and any other day', async () => {
    const page = await open('cell-when')
    expect(options(page)).toEqual(['Now12:40 PM', 'This evening6 PM', 'Tomorrow morning10 AM', 'Another day or timeChoose from the calendar'])
    expect(page.find('when-now').attributes('aria-pressed')).toBe('true')
    expect(page.find('zone').exists()).toBe(false)
    await page.press('when-tomorrow')
    expect(page.find('sheet').exists()).toBe(false)
    expect(words(page.find('cell-when'))).toBe('When: Tomorrow, 10 AM')
    expect(page.find('cell-when').classes()).toContain('is-planned')
    expect(words(page.find('line'))).toBe('Hours are for tomorrow, 10 AM.')
    expect(words(page.find('announcement'))).toBe('Hours are now for tomorrow, 10 AM.')
    // The hours are there already.
    expect(searches(page)).toHaveLength(1)
  })

  it('another day starts at tomorrow, 11 AM; a time that is over is refused in words', async () => {
    const page = await open('cell-when')
    await page.press('when-other')
    const value = (test: string) => (page.find(test).element as HTMLInputElement).value
    expect([value('when-day'), value('when-time')]).toEqual(['2026-12-24', '11:00'])
    await focused('when-day')

    await page.find('when-day').setValue('2026-12-23')
    await page.find('when-time').setValue('09:00')
    await page.view.get('.ody-when').trigger('submit')
    expect(page.find('when-wrong').text()).toBe('That time has passed. Choose a later one.')
    await page.find('when-time').setValue('')
    await page.view.get('.ody-when').trigger('submit')
    expect(page.find('when-wrong').text()).toBe('Choose a day and a time.')
    await page.find('when-time').setValue('20:15')
    expect(page.find('when-wrong').exists()).toBe(false)
    await page.view.get('.ody-when').trigger('submit')
    await page.settle()
    expect(words(page.find('cell-when'))).toBe('When: Today, 8:15 PM')
  })

  it('opened again, it shows what was chosen', async () => {
    const page = await open('cell-when')
    page.planner.setWhen({ kind: 'at', local: '2026-12-26T09:30' })
    await page.settle()
    await page.press('cell-when')
    expect((page.find('when-day').element as HTMLInputElement).value).toBe('2026-12-26')
    expect((page.find('when-time').element as HTMLInputElement).value).toBe('09:30')
    expect(page.find('when-now').attributes('aria-pressed')).toBe('false')
  })
})

describe('how far', () => {
  it('minutes, with the distance small under them; one tap looks for the same words again', async () => {
    const page = await open('cell-reach')
    expect(options(page)).toEqual(['15 min0.6 mi', '30 min1.1 mi', '45 min1.7 mi', '60 min2.3 mi', '10 min4 mi', '20 min8 mi', '40 min15.9 mi', '60 min23.9 mi'])
    expect(page.view.findAll('.ody-option[aria-pressed="true"]').map(words)).toEqual(['30 min1.1 mi'])
    await page.press('reach-drive-20')
    expect(page.find('cell-reach').text()).toBe('How far: 20 min drive')
    expect(searches(page)).toHaveLength(2)
    expect(searches(page)[1]!.body).toMatchObject({ query: 'museums', radius: { value: 12.8, unit: 'km' } })
  })

  it('the one that is chosen already changes nothing', async () => {
    const page = await open('cell-reach')
    await page.press('reach-walk-30')
    expect(page.find('sheet').exists()).toBe(false)
    expect(searches(page)).toHaveLength(1)
  })
})

describe('a place far from what is picked', () => {
  async function far() {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('add', 0)
    await page.press('add', 1)
    page.answers['/v1/locations/search'] = { results: [LISBON] }
    await page.press('cell-where')
    await page.find('place').setValue('Lisbon')
    await page.view.get('.ody-where form').trigger('submit')
    await page.settle()
    return page
  }

  it('is a question: nothing that was picked goes without one', async () => {
    const page = await far()
    expect(page.find('sheet').get('h2').text()).toBe('Start a new day in Alfama?')
    expect(page.find('sheet').text()).toContain('Alfama is far from the 2 places you picked in New York. A day can only be in one area, so a new day there removes your 2 places.')
    await page.press('keep-day')
    expect(page.planner.picks).toHaveLength(2)
    expect(page.find('cell-where').text()).toBe('Where: SoHo')
    expect(searches(page)).toHaveLength(1)
  })

  it('yes: a new day there, with the same words', async () => {
    const page = await far()
    await page.press('new-day')
    expect(page.planner.picks).toHaveLength(0)
    expect(page.view.get('h1').text()).toBe('3 places near Alfama')
    expect(searches(page)[1]!.body).toMatchObject({ query: 'museums' })
    expect(words(page.find('message'))).toBe('New day in Alfama.Undo')
    await page.press('undo')
    expect(page.planner.picks).toHaveLength(2)
    expect(page.view.get('h1').text()).toBe('3 places near SoHo')
  })
})

it('getting around: on foot or by car, for the day on screen', async () => {
  const page = await withList(await openPage(PlannerScreen))
  await page.press('add', 0)
  await page.press('add', 1)
  await page.press('main')
  await page.press('cell-mode')
  expect(page.find('sheet').get('h2').text()).toBe('How do you get around?')
  await page.press('mode-drive')
  expect(page.find('cell-mode').text()).toBe('Getting around: By car')
  expect(page.asked.filter((a) => a.what === 'POST /v1/plans').at(-1)!.body).toMatchObject({ mode: 'drive' })
})

it('a second sheet takes the place of the first, and Back closes both', async () => {
  const page = await openPage(PlannerScreen)
  await say(page, 'museums')
  await page.press('menu')
  await page.back()
  expect(page.find('sheet').exists()).toBe(false)
  expect(page.planner.screen).toBe('where')
})
