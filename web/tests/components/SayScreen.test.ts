import { mount } from '@vue/test-utils'
import { getActivePinia } from 'pinia'
import { describe, expect, it } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import PlannerScreen from '~/components/PlannerScreen.vue'
import { ART, LISBON, MARITIME, SOHO } from '../fixtures'
import { focused, glowing, openPage, say, withList, words } from './page'
import { asGuest, at, CODE, HOST, PATH, SAM } from './tripPage'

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

  it('theFirstStepCanPlanWhatIsPicked', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('add', 0)
    await page.press('step-1')
    // One place is no day yet: nothing here that cannot be pressed.
    expect(page.find('main').exists()).toBe(false)
    page.planner.togglePick(ART)
    await page.settle()
    expect(glowing(page)).toEqual(['Plan my day · 2 places'])

    // They can be looked at and taken out here, too, and put back.
    await page.press('earlier')
    expect(page.view.findAll('[data-test="row"] .ody-row-name').map((el) => el.text())).toEqual([MARITIME.name, ART.name])
    await page.press('add', 0)
    expect(words(page.find('message'))).toBe(`${MARITIME.name} taken out.Undo`)
    await page.press('undo')

    // Somebody who types wants to look for more first.
    await page.find('words').setValue('lunch')
    expect(glowing(page)).toEqual(['Search'])
    await page.find('words').setValue('')
    await page.press('main')
    expect(page.planner.screen).toBe('day')
  })

  it('what was typed is still there after a look at another page', async () => {
    const page = await openPage(PlannerScreen)
    await page.find('words').setValue('quiet gardens')
    page.view.unmount()
    const again = mount(PlannerScreen, { attachTo: document.body, global: { plugins: [getActivePinia()!, createRouter({ history: createMemoryHistory(), routes: [{ path: '/:all(.*)*', component: { render: () => null } }] })] } })
    await page.settle()
    expect((again.get('[data-test="words"]').element as HTMLInputElement).value).toBe('quiet gardens')
  })
})

it('theStripSaysWhoSeesMe', async () => {
  const seen = asGuest({ members: [HOST, { ...SAM, sharing: true, position: at(SOHO.lat, SOHO.lng) }] })
  const page = await openPage(PlannerScreen, {
    stored: { [`odyssey.trip.${CODE}`]: 'pass', 'odyssey.open-trip': JSON.stringify({ code: CODE, name: 'SoHo, Dec 23' }) },
    answers: { [PATH]: { trip: asGuest() }, [`${PATH}/me/position`]: { trip: seen } },
  })
  expect(words(page.find('trip-running'))).toBe("You're in a group trip: SoHo, Dec 23Open it")
  void page.trips.startSharing()
  await page.settle()
  // Nobody sees them before there is a position.
  expect(words(page.find('trip-running'))).toContain("You're in a group trip")
  page.device.found()
  await page.settle()
  expect(words(page.find('trip-running'))).toBe("You're on the group's map: SoHo, Dec 23Open it")
  page.answers[`${PATH}/me/position`] = { trip: asGuest({ over: true }) }
  await page.trips.stopSharing()
  await page.settle()
  // The trip is over: there is nothing to come back to.
  expect(page.find('trip-running').exists()).toBe(false)
})
