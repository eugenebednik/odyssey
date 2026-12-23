import { describe, expect, it } from 'vitest'
import PlannerScreen from '~/components/PlannerScreen.vue'
import { LISBON } from '../fixtures'
import { focused, openPage, say, withList } from './page'

describe('the first question', () => {
  it('is all there is on a first visit: no map, no settings, and nothing is asked of the device', async () => {
    const page = await openPage(PlannerScreen)
    expect(page.view.get('h1').text()).toBe('What do you feel like doing?')
    expect(page.text()).toContain("Say it in your own words. I'll show what's open nearby, you pick what you like, and I'll put it in order for your day.")
    expect(page.text()).toContain("No account needed. Your searches aren't kept. Privacy")
    expect(page.view.findAll('[data-test="idea"]').map((el) => el.text())).toEqual(['Museums', 'Food', 'A bike ride', 'Just explore'])
    expect(page.find('map').exists()).toBe(false)
    expect(page.find('cell-when').exists()).toBe(false)
    // A token without a name on it, and nothing else.
    expect(page.asked).toEqual([{ what: 'POST /v1/session', body: { client: 'web' } }])
    expect(page.planner.locating).toBe('no')
  })

  it('says what to do when nothing was typed, and stops saying it once something is', async () => {
    const page = await openPage(PlannerScreen)
    await say(page, '   ')
    expect(page.find('words-wrong').text()).toBe('Type a few words, or tap one of the ideas.')
    await focused('words')
    expect(page.planner.screen).toBe('say')
    await page.find('words').setValue('a')
    expect(page.find('words-wrong').exists()).toBe(false)
  })

  it('a tap on an idea looks for exactly those words', async () => {
    const page = await openPage(PlannerScreen)
    page.planner.setPlace(LISBON)
    await page.settle()
    await page.press('idea', 2)
    expect(page.asked.find((a) => a.what === 'POST /v1/venues/search')?.body).toMatchObject({ query: 'A bike ride' })
  })

  it('with a place it has the settings and the weather, and no introduction', async () => {
    const page = await openPage(PlannerScreen)
    page.planner.setPlace(LISBON)
    await page.settle()
    expect(page.find('cell-where').text()).toBe('Where: Alfama')
    expect(page.find('cell-reach').text()).toBe('How far: 30 min walk')
    expect(page.find('weather').exists()).toBe(true)
    expect(page.find('map').exists()).toBe(true)
    expect(page.text()).not.toContain('No account needed')
  })

  it.each([[1, 'Your place stays in your day.'], [2, 'Your 2 places stay in your day.']])('with %i picked it says that they stay', async (count, line) => {
    const page = await withList(await openPage(PlannerScreen))
    for (let i = 0; i < count; i++) await page.press('add', i)
    await page.press('step-1')
    expect(page.view.get('h1').text()).toBe('What else do you feel like?')
    expect(page.text()).toContain(line)
    expect((page.find('words').element as HTMLInputElement).value).toBe('')
  })
})
