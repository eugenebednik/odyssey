import { describe, expect, it } from 'vitest'
import PlannerScreen from '~/components/PlannerScreen.vue'
import { LISBON, SPRINGFIELDS } from '../fixtures'
import { failure, focused, glowing, openPage, say, withList, type Page } from './page'

async function lookFor(page: Page, place: string) {
  await page.find('place').setValue(place)
  await page.view.find('.ody-where form').trigger('submit')
  await page.settle()
}

describe('where to look', () => {
  it('asks once something is wanted, and says why', async () => {
    const page = await openPage(PlannerScreen)
    await say(page, 'museums')
    expect(page.view.get('h1').text()).toBe('Where should I look?')
    expect(page.text()).toContain('I\'ll look for "museums" around there.')
    expect(page.text()).toContain("Your browser asks first. I use it to search. If you make a day, its start stays only in this browser.")
    expect(page.asked.map((a) => a.what)).toEqual(['POST /v1/session'])
    expect(glowing(page)).toEqual(['Use my location'])
  })

  it('the glow goes to what was started: typing', async () => {
    const page = await openPage(PlannerScreen)
    await say(page, 'museums')
    await page.find('place').setValue('Lis')
    expect(glowing(page)).toEqual(['Look here'])
    await page.find('place').setValue('')
    expect(glowing(page)).toEqual(['Use my location'])
  })

  it('waits for the answer to the permission, and can be left', async () => {
    const page = await openPage(PlannerScreen)
    await say(page, 'museums')
    await focused('Where should I look?')
    await page.press('use-location')
    expect(page.find('finding').text()).toBe('Finding you. If your browser asks, choose Allow.')
    await focused('finding')
    await page.press('stop-finding')
    await focused('place')
    page.device.found() // too late: they are typing
    await page.settle()
    expect(page.planner.screen).toBe('where')
  })

  it('a position starts the search, and Back does not come here again', async () => {
    const page = await openPage(PlannerScreen)
    await say(page, 'museums')
    await page.press('use-location')
    page.device.found()
    await page.settle()
    expect(page.view.get('h1').text()).toBe('3 places near SoHo')
    await page.back()
    expect(page.view.get('h1').text()).toBe('What do you feel like doing?')
    expect(await page.back()).toBe(false)
  })

  it('a browser that blocks it gets another question, and is listened to', async () => {
    const page = await openPage(PlannerScreen, { permission: 'denied' })
    await say(page, 'museums')
    expect(page.view.get('h1').text()).toBe('Type a place to look around')
    expect(page.text()).toContain('Your browser isn\'t sharing your location. That\'s fine: a place works just as well. I\'ll look for "museums" there.')
    expect(page.find('place').attributes('placeholder')).toBe('For example: Lisbon')
    expect(page.text()).toContain("I'd rather share my location")
    expect(page.find('use-location').exists()).toBe(false)
    await focused('place')

    page.device.allow('granted')
    await page.settle()
    page.device.found()
    await page.settle()
    expect(page.planner.screen).toBe('pick')
  })

  it('no position: says so, with a way to try again', async () => {
    const page = await openPage(PlannerScreen)
    await say(page, 'museums')
    await page.press('use-location')
    page.device.failed(2)
    await page.settle()
    expect(page.find('place-wrong').text()).toBe("I couldn't find where you are. Type a place, or try again. Try again")
    await focused('place')
    await page.press('place-retry')
    page.device.found()
    await page.settle()
    expect(page.planner.screen).toBe('pick')
  })

  it.each([
    ['nothing typed', '', undefined, 'Type a city, an area or an address first.'],
    ['nothing of that name', 'Lisbonn', { results: [] }, 'I can\'t find "Lisbonn". Check the spelling, or add the country.'],
    ['no connection', 'Lisbon', new Error('offline'), 'I couldn\'t look for "Lisbon". You seem to be offline. Try again'],
    ['our fault', 'Lisbon', failure(502, 'upstream_failed'), 'I couldn\'t look for "Lisbon". Something went wrong on our side. Try again'],
  ])('%s: the text stays and the field has the focus', async (_, typed, answer, words) => {
    const page = await openPage(PlannerScreen)
    if (answer) page.answers['/v1/locations/search'] = answer
    await say(page, 'museums')
    await lookFor(page, typed)
    expect(page.find('place-wrong').text()).toBe(words)
    expect((page.find('place').element as HTMLInputElement).value).toBe(typed)
    await focused('place')
  })

  it('afterAReloadTheLocationCanBeUsedAgain', async () => {
    const first = await withList(await openPage(PlannerScreen))
    first.planner.useDevice()
    first.device.found()
    await first.settle()
    await first.press('add', 0)
    const kept = JSON.parse(localStorage.getItem('odyssey.day')!) as Record<string, unknown>
    first.view.unmount()
    const page = await openPage(PlannerScreen, { stored: { 'odyssey.day': JSON.stringify({ ...kept, placeSource: 'device' }) } })
    await page.press('cell-where')
    // It was where they were. Whether they still are, only the device can say.
    expect(page.find('use-location').exists()).toBe(true)
    expect(page.find('sheet').text()).not.toContain('That is where you are')
  })

  it('several of that name: one question more, one tap to answer it', async () => {
    const page = await openPage(PlannerScreen, { answers: { '/v1/locations/search': { results: SPRINGFIELDS } } })
    await say(page, 'museums')
    await lookFor(page, 'Springfield')
    expect(page.view.get('h1').text()).toBe('Which "Springfield"?')
    expect(page.text()).toContain('There is more than one.')
    expect(page.view.findAll('[data-test="choice"]')).toHaveLength(SPRINGFIELDS.length)
    expect(page.find('choice').get('small').text()).toBe('United States')

    await page.press('another')
    await focused('place')
    await lookFor(page, 'Springfield')
    await page.press('choice', 1)
    expect(page.planner.screen).toBe('pick')
    expect(page.asked.at(-1)!.what).not.toBe('POST /v1/locations/search')
  })

  it('from the cell: the same words at the new place', async () => {
    const page = await withList(await openPage(PlannerScreen))
    page.answers['/v1/locations/search'] = { results: [LISBON] }
    await page.press('cell-where')
    expect(page.find('sheet').get('h2').text()).toBe('Where should I look?')
    expect(page.find('sheet').text()).toContain('I\'ll look for "museums" at the new place.')
    await lookFor(page, 'Lisbon')
    expect(page.find('sheet').exists()).toBe(false)
    const searches = page.asked.filter((a) => a.what === 'POST /v1/venues/search')
    expect(searches).toHaveLength(2)
    expect(searches[1]!.body).toMatchObject({ query: 'museums' })
  })
})
