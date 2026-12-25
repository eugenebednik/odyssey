import { describe, expect, it, vi } from 'vitest'
import PlannerScreen from '~/components/PlannerScreen.vue'
import TripScreen from '~/components/TripScreen.vue'
import { DATE, LISBON_ZONE, makeMember, SOHO, NOW } from '../fixtures'
import { failure, focused, glowing, NEVER, openPage, words, type Page, type PageOptions } from './page'
import { asGuest, asHost, at, awayAndBack, CODE, HOST, openTrip, PATH, planOf, read, routeTo, SAM, STOPS } from './tripPage'

const invited = (answers: Record<string, unknown> = {}, options: PageOptions = {}) =>
  openPage(TripScreen, { ...options, answers: { [`${PATH}/open`]: { open: true }, ...answers } }, { code: CODE })
const posts = (page: Page, what: string) => page.asked.filter((a) => a.what === what)
const join = async (page: Page, name: string) => {
  await page.find('invite-name').setValue(name)
  await page.view.get('form').trigger('submit')
  await page.settle()
}
const joined = () => ({ trip: asGuest(), tripToken: 'pass' })

describe('the invitation', () => {
  it('says what it is, asks for a name, and says that nobody is shown by joining', async () => {
    const page = await invited()
    expect(read(page.find('invite'))).toBe("A friend invited you to a group trip You'll see the plan for the day and where to meet the others. No account needed. "
      + 'Your name, so the others know who joined Agree and join By joining you agree to the Terms: be kind, and use a name the others know. '
      + 'Nobody sees where you are unless you turn that on inside.')
    expect(glowing(page)).toEqual(['Agree and join'])
    expect(page.find('steps').exists()).toBe(false)
    expect(posts(page, `POST ${PATH}/join`)).toEqual([])
  })

  it('has the focus in the name where a keyboard is, and on the title of a phone', async () => {
    await invited({}, { wide: true })
    await focused('invite-name')
    await invited()
    await focused('A friend invited you to a group trip')
  })

  it('needs a name, and says so at the field', async () => {
    const page = await invited()
    await join(page, '   ')
    expect(read(page.find('invite-wrong'))).toBe('Type a name first. A nickname is fine.')
    expect(page.find('invite-name').attributes()).toMatchObject({ 'aria-invalid': 'true', 'aria-describedby': 'ody-name-wrong' })
    await focused('invite-name')
    await page.find('invite-name').setValue('S')
    expect(page.find('invite-wrong').exists()).toBe(false)
  })

  it('leads into the trip', async () => {
    const page = await invited({ [`${PATH}/join`]: joined() })
    await join(page, ' Sam ')
    expect(posts(page, `POST ${PATH}/join`)).toEqual([{ what: `POST ${PATH}/join`, body: { displayName: 'Sam' } }])
    expect(page.find('trip').exists()).toBe(true)
    await focused('Group trip: SoHo, Dec 23')
  })

  it.each([
    [failure(409, 'trip_full'), 'This trip is full. Ask your friend to make room.'],
    [new Error('offline'), 'You seem to be offline.'],
  ])('keeps the name when joining fails', async (answer, text) => {
    const page = await invited({ [`${PATH}/join`]: answer })
    await join(page, 'Sam')
    expect(read(page.find('invite-wrong'))).toBe(text)
    expect((page.find('invite-name').element as HTMLInputElement).value).toBe('Sam')
    expect(page.find('invite-name').attributes('aria-invalid')).toBeUndefined()
    expect(read(page.find('join'))).toBe('Agree and join')
  })

  it('is the same however the link was sent on: in small letters, with a full stop behind it', async () => {
    const page = await openPage(TripScreen, { answers: { [`${PATH}/open`]: { open: true } } }, { code: 'k7m2pq4t.' })
    expect(page.find('invite').exists()).toBe(true)
  })
})

describe('a link that leads nowhere', () => {
  it.each([failure(404, 'trip_not_found'), failure(410, 'trip_ended')])('says so before anybody types a name', async (answer) => {
    const page = await invited({ [`${PATH}/open`]: answer })
    expect(read(page.find('invite-dead'))).toBe("This invite doesn't work any more The trip has ended, or part of the link is missing. Ask your friend to send it again. Plan a day of my own")
    expect(glowing(page)).toEqual(['Plan a day of my own'])
    await page.press('own-day')
    expect(window.location.pathname).toBe('/')
  })

  it('is not what a line that is down is taken for', async () => {
    const page = await invited({ [`${PATH}/open`]: new Error('offline') })
    expect(read(page.find('trip-failed'))).toBe("I couldn't open this trip You seem to be offline. Try again")
    expect(page.find('message').exists()).toBe(false)
    page.answers[`${PATH}/open`] = { open: true }
    await page.press('open-again')
    expect(page.find('invite').exists()).toBe(true)
  })

  // The pass of a trip that is over is still in the browser: it must not be asked for a name again.
  it('does not invite somebody who was in it', async () => {
    const page = await openTrip(asGuest(), { answers: { [PATH]: failure(410, 'trip_ended') } })
    expect(page.find('invite').exists()).toBe(false)
    expect(page.find('invite-dead').exists()).toBe(true)
  })

  it('waits without a word that could be wrong', async () => {
    const page = await invited({ [`${PATH}/open`]: NEVER })
    expect(page.view.get('h1').text()).toBe('Opening the trip')
    expect(glowing(page)).toEqual([])
  })
})

describe('the trip', () => {
  it('starts with where the group is now, then the switch, the people, the day and the ways out', async () => {
    const page = await openTrip(asGuest())
    expect(read(page.find('card'))).toBe('Next stop for everyone City Museum of Art The group is there 12:20 – 1:20 PM.')
    expect(glowing(page)).toEqual(['Directions to the groupCity Museum of Art'])
    expect(page.find('main').attributes('href')).toContain('google.com/maps')
    expect(read(page.find('switch'))).toBe("Show me on the map Off. The others see only your name.")
    expect(page.view.find('[data-test=card] + [data-test=switch]').exists()).toBe(true)
    expect(page.view.findAll('[data-test=person]').map(words)).toEqual(['AAna, started the tripNot on the map', 'SSam (you)Not on the map'])
    expect(page.view.findAll('[data-test=trip-stop]').map(words)).toEqual(['1Maritime Museum10 – 11 AM, done', '2City Museum of Art12:20 – 1:20 PM, next', '3Corner Market1:40 – 2:40 PM'])
    expect(page.text()).toContain('2 people')
    expect(page.text()).toContain('The day, Wed, Dec 23')
    expect(page.view.findAll('.ody-trip-out button').map(words)).toEqual(['Plan a day of my own', 'Report this day', 'Leave the trip'])
    // The code of the invite is nowhere to be read.
    expect(page.text()).not.toContain(CODE)
  })

  it('knows somebody who is in it, and asks for no name', async () => {
    const page = await openTrip(asGuest())
    expect(page.find('invite').exists()).toBe(false)
    expect(posts(page, `POST ${PATH}/join`)).toEqual([])
  })

  it('gives the host other ways out, and the one who set the day a way to take it off', async () => {
    const outs = async (trip = asHost()) => (await openTrip(trip)).view.findAll('.ody-trip-out button').map(words)
    expect(await outs()).toEqual(['Take this day off the trip', 'End the trip for everyone'])
    expect(await outs(asHost({ sharedPlan: null }))).toEqual(['End the trip for everyone'])
    expect(await outs(asGuest({ sharedPlan: planOf(STOPS, { setBy: 'Sam' }) }))).toEqual(['Plan a day of my own', 'Take this day off the trip', 'Leave the trip'])
  })

  it('says the day with the time when it is not today', async () => {
    const plan = planOf()
    const page = await openTrip(asGuest({ sharedPlan: { ...plan, plan: { ...plan.plan, date: '2026-12-24' } } }))
    expect(read(page.find('card'))).toBe('Next stop for everyone Maritime Museum The group is there Thu, Dec 24, 10 – 11 AM.')
  })

  it('shows another stop in the card, and leads there', async () => {
    const page = await openTrip(asGuest())
    await page.view.findAll('[data-test=trip-stop] button')[2]!.trigger('click')
    await page.settle()
    expect(read(page.find('card'))).toBe('Stop 3 Corner Market The group is there 1:40 – 2:40 PM.')
    expect(glowing(page)).toEqual(['Directions to stop 3Corner Market'])
    await focused('Corner Market')
    await page.view.findAll('[data-test=trip-stop] button')[0]!.trigger('click')
    await page.settle()
    expect(read(page.find('card'))).toContain('The group was there 10 – 11 AM.')
  })

  it('has no button without a plan, nor when the day is over', async () => {
    const none = await openTrip(asGuest({ sharedPlan: null }))
    expect(read(none.find('card'))).toBe('No plan yet It shows here by itself when someone adds one.')
    expect(none.find('main').exists()).toBe(false)
    const over = await openTrip(asGuest({ sharedPlan: planOf(STOPS.slice(0, 1)) }))
    expect(read(over.find('card'))).toBe('The day is done')
    expect(over.find('main').exists()).toBe(false)
  })

  it('aTripWithoutADayAsksTheHostForOne', async () => {
    // Also before anybody has joined: there is nothing to invite them to yet.
    for (const members of [[makeMember(), { ...SAM, isYou: false }], [makeMember()]]) {
      const page = await openTrip(asHost({ sharedPlan: null, members }))
      expect(read(page.find('card'))).toBe('No plan yet Plan a day and send it to the group.')
      expect(glowing(page)).toEqual(['Plan a day'])
      await page.press('main')
      expect([window.location.pathname, page.planner.when]).toEqual(['/', { kind: 'now' }])
    }
  })

  it('theTimesThereAreExplained', async () => {
    const lisbon = planOf()
    const page = await openTrip(asGuest({ sharedPlan: { ...lisbon, plan: { ...lisbon.plan, timeZone: LISBON_ZONE } } }))
    expect(words(page.find('there'))).toBe("These are the times there. It's 5:40 PM there now.")
    expect((await openTrip(asGuest())).find('there').exists()).toBe(false)
    // No times on it, so nothing to explain.
    const bare = planOf(STOPS.map(({ name, lat, lng }) => ({ name, lat, lng })))
    expect((await openTrip(asGuest({ sharedPlan: { ...bare, plan: { ...bare.plan, timeZone: LISBON_ZONE } } }))).find('there').exists()).toBe(false)
  })

  it('takes the way and the button away with the day, and says who did not', async () => {
    const page = await openTrip(asGuest())
    page.answers[PATH] = { trip: asGuest({ sharedPlan: null }) }
    await awayAndBack(page)
    expect(read(page.find('message'))).toBe('The day was taken off the trip.')
    expect(page.find('main').exists()).toBe(false)
    expect(read(page.find('card'))).toContain('No plan yet')
  })

  it('shows somebody on the map, and everybody once there are two', async () => {
    const one = await openTrip(asGuest({ members: [{ ...HOST, position: at(40.72, -74) }, SAM] }))
    expect(one.view.findAll('[data-test=person] button.ody-list-row').map(words)).toEqual(['AAna, started the tripOn the mapShow'])
    expect(one.find('show-everyone').exists()).toBe(false)
    const two = await openTrip(asGuest({ members: [{ ...HOST, position: at(40.72, -74) }, { ...SAM, position: at(40.73, -74) }] }))
    expect(read(two.find('show-everyone'))).toBe('Show everyone')
  })

  it('measures the way from here, and by car if that is wanted', async () => {
    const page = await openTrip(asGuest(), { permission: 'granted' })
    expect(page.find('way').exists()).toBe(false)
    page.device.found()
    await page.settle()
    expect(read(page.find('way'))).toBe('23 min walk for you. Go by car')
    await page.press('way-mode')
    expect(read(page.find('way'))).toBe('6 min drive for you. Go on foot')
  })
})

describe('a trip of several days', () => {
  const DAYS = { lastDay: '2026-12-28', timeZone: 'America/New_York', endsAt: '2026-12-29T05:00:00Z', expiresAt: '2027-01-28T05:00:00Z' }
  const OVER = { ...DAYS, over: true }
  const changes = (page: Page) => page.asked.filter((a) => a.what === `PATCH ${PATH}`).map((a) => a.body)
  const lastDay = (page: Page) => page.find('last-day-field').element as HTMLInputElement

  it('everyone reads the last day, and its host can change it', async () => {
    expect(read((await openTrip(asGuest(DAYS))).find('last-day'))).toBe('Last day: Mon, Dec 28')
    expect(read((await openTrip(asHost(DAYS))).find('last-day'))).toBe('Last day: Mon, Dec 28 Change')
    // Started by an older app.
    expect(read((await openTrip(asHost())).find('last-day'))).toBe('Last day: not set Change')
    expect((await openTrip(asGuest())).find('last-day').exists()).toBe(false)
  })

  it('the host moves the last day', async () => {
    const page = await openTrip(asHost(DAYS))
    await page.press('change-last-day')
    expect(read(page.find('sheet'))).toBe('When does the trip end? Last day Going for several days? Choose the last one. After it, nobody is shown on the map. Save')
    expect([lastDay(page).value, lastDay(page).min, lastDay(page).max]).toEqual(['2026-12-28', DATE, '2027-12-23'])
    expect(glowing(page)).toEqual(['Save'])
    // Emptied, or typed: no day a trip can end on.
    for (const wrong of ['', '2026-12-22', '2028-01-01']) {
      await page.find('last-day-field').setValue(wrong)
      await page.view.get('#ody-last-day-form').trigger('submit')
      expect(read(page.find('last-day-wrong'))).toBe('Choose Wed, Dec 23 or a later day, at most a year ahead.')
    }
    expect(changes(page)).toEqual([])

    await page.find('last-day-field').setValue('2026-12-30')
    expect(page.find('last-day-wrong').exists()).toBe(false)
    page.answers[PATH] = new Error('offline')
    await page.view.get('#ody-last-day-form').trigger('submit')
    await page.settle()
    expect(read(page.find('last-day-failed'))).toBe("That didn't work. You seem to be offline.")
    page.answers[PATH] = { trip: asHost({ ...DAYS, lastDay: '2026-12-30' }) }
    await page.view.get('#ody-last-day-form').trigger('submit')
    await page.settle()
    expect(changes(page)).toEqual([{ lastDay: '2026-12-30', timeZone: 'America/New_York' }, { lastDay: '2026-12-30', timeZone: 'America/New_York' }])
    expect(page.find('sheet').exists()).toBe(false)
    expect(read(page.find('last-day'))).toContain('Wed, Dec 30')
    expect(read(page.find('message'))).toBe('The last day is now Wed, Dec 30.')
    // Saved as it was: nothing to ask the server for.
    await page.press('change-last-day')
    await page.view.get('#ody-last-day-form').trigger('submit')
    await page.settle()
    expect(page.find('sheet').exists()).toBe(false)
    expect(changes(page)).toHaveLength(2)
  })

  it('between two days: the next one comes, and its host plans it', async () => {
    const done = { ...DAYS, sharedPlan: planOf(STOPS.slice(0, 1)) }
    const page = await openTrip(asGuest(done))
    expect(read(page.find('card'))).toBe('This day is over. The next one shows here once it is added.')
    expect(page.find('main').exists()).toBe(false)
    expect(page.find('switch').exists()).toBe(true)

    // Also a host nobody has joined yet: the day comes first.
    for (const members of [[makeMember(), { ...SAM, isYou: false }], [makeMember()]]) {
      const host = await openTrip(asHost({ ...done, members }))
      expect(glowing(host)).toEqual(['Plan the next day'])
      expect(host.find('invite-more').exists()).toBe(true)
      await host.press('main')
      expect(window.location.pathname).toBe('/')
      // theNextDayIsPlannedForTheNextDay
      expect(host.planner.when).toEqual({ kind: 'at', local: '2026-12-24T10:00' })
      expect(host.planner.whenCell.text).toBe('Tomorrow, 10\u00a0AM')
    }
  })

  it('lookingAtAStopDoesNotUndoTheEndOfTheDay', async () => {
    const page = await openTrip(asHost({ ...DAYS, sharedPlan: planOf(STOPS.slice(0, 1)) }))
    await page.view.get('[data-test=trip-stop] button').trigger('click')
    await page.settle()
    expect(read(page.find('card'))).toMatch(/^This day is over\. The next one shows here once it is added\. .*Maritime Museum/)
    await focused('Maritime Museum')
    // One button glows, and it is still the next day. The way to the stop is there, quietly.
    expect(glowing(page)).toEqual(['Plan the next day'])
    expect(page.find('looked-directions').attributes('href')).toContain('google.com/maps')

    // Nothing glows for a guest.
    const guest = await openTrip(asGuest({ ...DAYS, sharedPlan: planOf(STOPS.slice(0, 1)) }))
    await guest.view.get('[data-test=trip-stop] button').trigger('click')
    await guest.settle()
    expect([glowing(guest), guest.find('main').exists(), guest.find('looked-directions').exists()]).toEqual([[], false, true])
  })

  it('nobodyStaysOnTheMapWithoutASignal', async () => {
    const page = await openTrip(asGuest({ ...DAYS, members: [{ ...HOST, position: at(40.72, -74) }, SAM] }))
    const ana = () => words(page.view.findAll('[data-test=person]')[0]!)
    expect(ana()).toContain('On the map')
    page.answers[PATH] = new Error('offline')
    vi.setSystemTime(NOW.getTime() + 6 * 60_000)
    await awayAndBack(page)
    expect(ana()).toContain('Not on the map')
  })

  it('aTripThatIsOverCanGoOn', async () => {
    const page = await openTrip(asHost(OVER))
    expect(read(page.find('card'))).toBe('The trip is over. Nobody is on the map any more. Going on? Change the last day.')
    expect(glowing(page)).toEqual(['Plan a day of my own'])
    await page.press('go-on')
    await focused('When does the trip end?')
  })

  it('sharingStopsTheMomentTheTripIsOver', async () => {
    const page = await openTrip(asGuest({ ...DAYS, members: [HOST, { ...SAM, sharing: true, position: at(SOHO.lat, SOHO.lng) }] }))
    page.answers[PATH] = { trip: asGuest(OVER) }
    await awayAndBack(page)
    expect(read(page.find('card'))).toBe('The trip is over. Nobody is on the map any more.')
    expect(page.planner.announcement).toBe('The trip is over. Nobody is on the map any more.')
    expect(page.view.findAll('[data-test=person]').map(words)).toEqual(['AAna, started the tripNot on the map', 'SSam (you)Not on the map'])
    for (const gone of ['switch', 'invite-more', 'way']) expect(page.find(gone).exists(), gone).toBe(false)
    // Nothing else to do here, and that said once.
    expect(glowing(page)).toEqual(['Plan a day of my own'])
    expect(page.view.findAll('.ody-trip-out button').map(words)).toEqual(['Leave the trip'])
    await page.press('main')
    expect(window.location.pathname).toBe('/')
  })

  it('is over for a host who was alone in it, too, and a later day makes it go on', async () => {
    const alone = { members: [makeMember()] }
    const page = await openTrip(asHost({ ...OVER, ...alone, lastDay: '2026-12-22' }))
    expect(read(page.find('card'))).toBe('The trip is over. Nobody is on the map any more. Going on? Change the last day.')
    expect(glowing(page)).toEqual(['Plan a day of my own'])
    await page.press('change-last-day')
    expect(lastDay(page).value).toBe(DATE)
    page.answers[PATH] = { trip: asHost({ ...DAYS, ...alone, lastDay: DATE }) }
    await page.view.get('#ody-last-day-form').trigger('submit')
    await page.settle()
    expect(page.find('switch').attributes('aria-checked')).toBe('false')
    expect(glowing(page)).toEqual(['Send the invite'])
  })

  it('that was over and is deleted was not ended by its host', async () => {
    const page = await openTrip(asGuest(OVER))
    page.answers[PATH] = failure(410, 'trip_ended')
    await awayAndBack(page)
    expect(page.view.get('h1').text()).toBe('This trip has ended')
  })

  it('somebody far away reads how far, and Google Maps chooses how to get there', async () => {
    const far = (body: { stopIndex?: number }) => ({ ...routeTo(body), minutes: 4000, distanceMeters: 5_570_400, estimated: true })
    const page = await openTrip(asGuest(DAYS), { permission: 'granted', answers: { [`${PATH}/me/route`]: far } })
    page.device.found()
    await page.settle()
    expect(read(page.find('way'))).toBe("You're about 3,460 mi away. Go by car")
    expect(page.find('main').attributes('href')).not.toContain('travelmode')
    await page.press('way-mode')
    // It is no nearer on foot.
    expect(read(page.find('way'))).toBe("You're about 3,460 mi away.")
  })
})

describe('a host who is alone', () => {
  const alone = () => asHost({ members: [makeMember()] })

  it('is asked to send the link first', async () => {
    const page = await openTrip(alone())
    expect(read(page.find('card'))).toBe('Your trip is ready Send the link to the people coming with you. They only type a name.')
    expect(glowing(page)).toEqual(['Send the invite'])
    expect(page.find('invite-more').exists()).toBe(false)
    expect(page.text()).toContain('1 person')
  })

  it('copies it on a computer, and says so', async () => {
    const page = await openTrip(alone(), { wide: true })
    const writeText = vi.fn(async () => {})
    Object.assign(navigator, { clipboard: { writeText } })
    await page.press('main')
    expect(writeText).toHaveBeenCalledExactlyOnceWith('https://odyssey.example/t/K7M2PQ4T')
    expect(read(page.find('message'))).toBe('The invite is copied. Paste it into a message.')
  })

  it('shows it when it can be neither shared nor copied', async () => {
    const page = await openTrip(alone(), { wide: true })
    await page.press('main')
    expect((page.find('invite-link').element as HTMLInputElement).value).toBe('https://odyssey.example/t/K7M2PQ4T')
    await focused('invite-link')
  })

  it('opens the share menu of a phone, and closing that is no failure', async () => {
    const page = await openTrip(alone())
    const share = vi.fn(async () => { throw new DOMException('closed', 'AbortError') })
    Object.assign(navigator, { share })
    await page.press('main')
    expect(share).toHaveBeenCalledOnce()
    expect(page.find('invite-link').exists()).toBe(false)
    expect(page.find('message').exists()).toBe(false)
  })
})

describe('the switch', () => {
  const on = () => asGuest({ members: [HOST, { ...SAM, sharing: true, position: at(SOHO.lat, SOHO.lng) }] })

  it('says "on the map" only once the server has it, and "off" again when it is off', async () => {
    const page = await openTrip(asGuest(), { answers: { [`${PATH}/me/position`]: { trip: on() } } })
    expect(page.find('switch').attributes()).toMatchObject({ 'role': 'switch', 'aria-checked': 'false' })
    await page.press('switch')
    expect(read(page.find('switch'))).toBe('Show me on the map Finding you. Nobody sees you yet.')
    expect(page.find('switch').attributes('aria-checked')).toBe('false')
    page.device.found()
    await page.settle()
    expect(read(page.find('switch'))).toBe("You're on the map The others see you while this page is open, until the trip is over.")
    expect(page.find('switch').attributes('aria-checked')).toBe('true')
    expect(page.planner.announcement).toBe("You're on the map. The others see you while this page is open, until the trip is over.")
    page.answers[`${PATH}/me/position`] = { trip: asGuest() }
    await page.press('switch')
    expect(posts(page, `DELETE ${PATH}/me/position`)).toHaveLength(1)
    expect(read(page.find('switch'))).toBe('Show me on the map Off. The others see only your name.')
  })

  it('after a reload it is off, and says how long the others still see the last place', async () => {
    const page = await openTrip(on())
    expect(read(page.find('switch'))).toBe('Show me on the map Off since this page was loaded again. The others see your last place until 12:45\u202fPM.'.replace(/\s/g, ' '))
    expect(page.find('switch').attributes('aria-checked')).toBe('false')
    expect(posts(page, `PUT ${PATH}/me/position`)).toHaveLength(0)
  })

  it('a second press takes back the first while it is still looking', async () => {
    const page = await openTrip(asGuest(), { answers: { [`${PATH}/me/position`]: { trip: asGuest() } } })
    await page.press('switch')
    await page.press('switch')
    expect(read(page.find('switch'))).toContain('Off. The others see only your name.')
  })

  it('says what blocks it, and how to change that', async () => {
    const page = await openTrip(asGuest(), { answers: { [`${PATH}/me/position`]: { trip: asGuest() } } })
    await page.press('switch')
    page.device.failed(1)
    await page.settle()
    expect(read(page.find('switch'))).toBe('Show me on the map Off. Your browser is blocking your location. Allow it beside the web address, then switch this on again.')
    expect(page.find('switch').attributes('aria-checked')).toBe('false')
  })

  it('does not say "off" when it could not be switched off', async () => {
    const page = await openTrip(asGuest(), { answers: { [`${PATH}/me/position`]: { trip: on() } } })
    await page.press('switch')
    page.device.found()
    await page.settle()
    page.answers[`${PATH}/me/position`] = new Error('offline')
    await page.press('switch')
    expect(read(page.find('switch'))).toBe("You're still on the map I couldn't take you off. Trying again.")
    expect(page.find('switch').attributes('aria-checked')).toBe('true')
  })
})

describe('leaving, ending, taking the day off', () => {
  it('leaves after one question, goes to the first page, and offers the way back', async () => {
    const page = await openTrip(asGuest())
    await page.press('leave')
    await focused('Leave this trip?')
    expect(read(page.find('sheet'))).toBe('Leave this trip? Your name and place on the map are deleted. You can join again with the same link. Stay Leave the trip')
    expect(glowing(page)).toEqual([])
    await page.press('question-no')
    expect(posts(page, `DELETE ${PATH}/me`)).toEqual([])
    await page.press('leave')
    await page.press('question-yes')
    await vi.waitFor(() => expect(window.location.pathname).toBe('/'))
    expect(posts(page, `DELETE ${PATH}/me`)).toHaveLength(1)
    expect(localStorage.getItem(`odyssey.trip.${CODE}`)).toBeNull()
    expect(page.planner.message).toMatchObject({ text: 'You left the trip. The same link lets you back in.', action: { label: 'Join again' } })
    expect(page.planner.sheet).toBeNull()
  })

  it('leavingATripThatIsOverPromisesNothing', async () => {
    const page = await openTrip(asGuest({ over: true }))
    await page.press('leave')
    await focused('Leave this trip?')
    expect(read(page.find('sheet'))).toBe('Leave this trip? Your name is deleted from the trip. Stay Leave the trip')
    await page.press('question-yes')
    await vi.waitFor(() => expect(window.location.pathname).toBe('/'))
    expect([page.planner.message?.text, page.planner.message?.action]).toEqual(['You left the trip.', undefined])
    expect(localStorage.getItem('odyssey.left-trip')).toBeNull()
  })

  it('stays, and says why, when leaving did not work', async () => {
    const page = await openTrip(asGuest(), { answers: { [`${PATH}/me`]: new Error('offline') } })
    await page.press('leave')
    ;(page.find('question-yes').element as HTMLElement).focus()
    await page.press('question-yes')
    expect(read(page.find('question-wrong'))).toBe("That didn't work. You seem to be offline.")
    expect(page.find('trip').exists()).toBe(true)
    await focused('question-yes')
    // Said once, in the question; nothing of it is left behind it.
    await page.press('question-no')
    expect(page.find('trip-problem').exists()).toBe(false)
    expect(page.find('message').exists()).toBe(false)
  })

  it('ends it for everyone', async () => {
    const page = await openTrip(asHost())
    await page.press('end')
    expect(read(page.find('sheet'))).toBe("End the trip for everyone? The link stops working, and everyone's place on the map is deleted. This can't be undone. Keep the trip End it for everyone")
    await page.press('question-yes')
    await vi.waitFor(() => expect(window.location.pathname).toBe('/'))
    expect(page.planner.message?.text).toBe('The trip has ended for everyone.')
  })

  it('takes the day off, and stays in the trip', async () => {
    const page = await openTrip(asHost(), { answers: { [`${PATH}/plan`]: { trip: asHost({ sharedPlan: null }) } } })
    await page.press('take-off')
    expect(read(page.find('sheet'))).toBe('Take the day off for everyone? Keep it Take it off')
    await page.press('question-yes')
    expect(page.find('sheet').exists()).toBe(false)
    expect(read(page.find('card'))).toContain('No plan yet')
    expect(page.find('take-off').exists()).toBe(false)
  })

  it('says to the others that the host ended it, and once', async () => {
    const page = await openTrip(asGuest())
    page.answers[PATH] = failure(410, 'trip_ended')
    await awayAndBack(page)
    expect(read(page.find('invite-dead'))).toBe("The host ended this trip Everyone's place on the map is deleted, and the link doesn't work any more. Plan a day of my own")
    expect(page.find('message').exists()).toBe(false)
    await focused('The host ended this trip')
  })
})

describe('"Join again"', () => {
  const leave = async (answers: Record<string, unknown>) => {
    localStorage.setItem('odyssey.left-trip', JSON.stringify({ code: CODE, name: 'SoHo, Dec 23' }))
    const page = await openPage(PlannerScreen, { answers })
    page.planner.tell({ text: 'You left the trip. The same link lets you back in.', seconds: null, action: { label: 'Join again', run: () => void page.trips.rejoin('Sam') } })
    await page.settle()
    return page
  }

  it('leads into the trip', async () => {
    const page = await leave({ [`${PATH}/join`]: joined() })
    await page.press('message-action')
    expect(window.location.pathname).toBe(`/t/${CODE}`)
  })

  it('says when it did not work, and "Try again" leads into the trip as well', async () => {
    const page = await leave({ [`${PATH}/join`]: new Error('offline') })
    ;(page.find('message-action').element as HTMLElement).focus()
    await page.press('message-action')
    expect(read(page.find('message'))).toBe('You seem to be offline.Try again')
    await focused('message-retry')
    page.answers[`${PATH}/join`] = joined()
    await page.press('message-retry')
    expect(window.location.pathname).toBe(`/t/${CODE}`)
    expect(page.find('message').exists()).toBe(false)
  })
})

describe('"My day"', () => {
  it('is there for somebody who has one, in place of "Plan a day of my own"', async () => {
    const page = await openTrip(asGuest())
    expect(page.find('my-day').exists()).toBe(false)
    page.planner.setPlace(SOHO)
    await page.planner.say('museums')
    await page.settle()
    page.planner.togglePick(page.planner.current!.venues[0]!)
    await page.settle()
    expect(page.find('my-day').exists()).toBe(true)
    expect(page.find('own-day').exists()).toBe(false)
  })
})

describe('when somebody should not be there', () => {
  const KIM = makeMember({ id: 'member-kim', displayName: 'Kim', isHost: false, isYou: false, position: at(40.72, -73.99) })
  const guests = (kim: Partial<typeof KIM> = {}) => asGuest({ members: [HOST, SAM, { ...KIM, ...kim }] })
  const hosts = (kim: Partial<typeof KIM> = {}, trip = {}) => asHost({ members: [makeMember(), { ...KIM, ...kim }], ...trip })
  const kimPath = `${PATH}/members/member-kim`

  it('aPersonIsReportedWithTwoTaps', async () => {
    const page = await openTrip(guests(), { answers: { [`${kimPath}/reports`]: { trip: guests() }, [`${kimPath}/block`]: { trip: guests({ blocked: true, position: null }) } } })
    await page.press('more', 1)
    expect(words(page.find('sheet'))).toBe("KimReport KimAna started the trip and reads it. Kim isn't told.Block KimYou don't see each other on the map any more. Kim isn't told.")
    await page.press('report')
    expect(words(page.find('sheet'))).toBe('What is wrong with Kim?Ana sees this, but not who sent it.Unkind or threateningOffensive name or wordsNobody knows this personSomething elseIs it serious? Write to us as well.')
    await page.press('reason-offensive')
    expect(posts(page, `POST ${kimPath}/reports`)).toEqual([{ what: `POST ${kimPath}/reports`, body: { reason: 'offensive' } }])
    expect(page.find('sheet').exists()).toBe(false)
    expect(words(page.find('message'))).toBe('Ana sees this now.Block Kim')
    await page.press('message-action')
    await page.settle()
    expect(posts(page, `PUT ${kimPath}/block`)).toHaveLength(1)
    expect(read(page.view.findAll('[data-test=person]')[2]!)).toContain('Blocked')
  })

  it('stays open, and says so, when it did not get there', async () => {
    const page = await openTrip(guests(), { answers: { [`${kimPath}/reports`]: new Error('offline') } })
    await page.press('more', 1)
    await page.press('report')
    await page.press('reason-other')
    expect(read(page.find('report-wrong'))).toBe("That didn't work. You seem to be offline.")
    page.answers[`${kimPath}/reports`] = { trip: guests() }
    await page.press('reason-other')
    expect(page.find('sheet').exists()).toBe(false)
  })

  it('theOrganizerIsNotReportedToThemselves', async () => {
    const page = await openTrip(guests())
    await page.press('more', 0)
    expect(page.find('report').exists()).toBe(false)
    expect(words(page.find('write-to-us'))).toBe('Something wrong with Ana?Ana started the trip and would read a report. Write to us instead.')
    expect(page.find('write-to-us').attributes('href')).toMatch(/^https:\/\/.+#contact$/)
    expect(page.find('block').exists()).toBe(true)
  })

  it('blockedPeopleDoNotSeeEachOther, until it is taken back', async () => {
    const page = await openTrip(guests({ blocked: true, position: null }), { answers: { [`${kimPath}/block`]: { trip: guests() } } })
    await page.press('more', 1)
    await page.press('unblock')
    expect(posts(page, `DELETE ${kimPath}/block`)).toHaveLength(1)
    expect(words(page.find('message'))).toBe('You and Kim see each other on the map again.')
  })

  it('theOrganizerIsToldWhatAndNotByWhom', async () => {
    const page = await openTrip(hosts({ reports: ['offensive', 'spam'] }), { answers: { [`${kimPath}/reports`]: { trip: hosts() } } })
    expect(words(page.find('message'))).toBe('Somebody reported Kim.Look')
    expect(read(page.find('reported'))).toBe('Reported: offensive name or words, something else')
    await page.press('message-action')
    await page.settle()
    expect(read(page.find('person-reported'))).toBe('Reported: offensive name or words, something else.')
    expect(page.view.findAll('[data-test=sheet] .ody-option').map((o) => o.attributes('data-test'))).toEqual(['remove', 'keep', 'block'])
    await page.press('keep')
    expect(posts(page, `DELETE ${kimPath}/reports`)).toHaveLength(1)
    expect(page.find('reported').exists()).toBe(false)
    expect(page.find('sheet').exists()).toBe(false)
  })

  it('removingClosesTheInvite, theInviteOpensAgain', async () => {
    const without = asHost({ members: [makeMember(), { ...SAM, isYou: false }], inviteOpen: false })
    const page = await openTrip(asHost({ members: [makeMember(), { ...SAM, isYou: false }, KIM] }), { answers: { [kimPath]: { trip: without } } })
    await page.press('more', 1)
    await page.press('remove')
    expect(words(page.find('sheet'))).toBe("Remove Kim from the trip?Kim's name and place on the map are deleted. The link lets nobody new in until you open it again.Keep KimRemove Kim")
    page.answers[PATH] = { trip: without }
    await page.press('question-yes')
    await page.settle()
    expect(posts(page, `DELETE ${kimPath}`)).toHaveLength(1)
    expect(page.find('sheet').exists()).toBe(false)
    expect(words(page.find('message'))).toBe('Kim is out of the trip.')
    expect(page.find('invite-more').exists()).toBe(false)
    expect(read(page.find('invite-closed'))).toBe('The link lets nobody new in. Let people join again')
    page.answers[PATH] = { trip: { ...without, inviteOpen: true } }
    await page.press('open-invite')
    expect(posts(page, `PATCH ${PATH}`)).toEqual([{ what: `PATCH ${PATH}`, body: { inviteOpen: true } }])
    expect(page.find('invite-more').exists()).toBe(true)
  })

  it('whoWasRemovedIsToldSo', async () => {
    const page = await openTrip(guests())
    page.answers[PATH] = failure(404, 'not_a_member')
    await awayAndBack(page)
    expect(read(page.view.get('h1'))).toBe("You're not in this trip any more")
    expect(page.text()).toContain('Your name and your place on the map are deleted.')
  })

  it('aReportedDayIsTakenOffOrKept', async () => {
    const guest = await openTrip(asGuest(), { answers: { [`${PATH}/plan/reports`]: { trip: asGuest() } } })
    await guest.press('report-day')
    expect(guest.find('reason-stranger').exists()).toBe(false)
    await guest.press('reason-unkind')
    expect(posts(guest, `POST ${PATH}/plan/reports`)).toEqual([{ what: `POST ${PATH}/plan/reports`, body: { reason: 'unkind' } }])
    expect(words(guest.find('message'))).toBe('Ana sees this now.')

    const host = await openTrip(asHost({ sharedPlan: planOf(STOPS, { reports: ['unkind'] }) }), { answers: { [`${PATH}/plan/reports`]: { trip: asHost() } } })
    expect(words(host.find('message'))).toBe('Somebody reported the day.Look')
    expect(read(host.find('day-reported'))).toBe('This day was reported: unkind or threatening. Take this day off the trip Keep it')
    await host.press('reported-keep')
    expect(posts(host, `DELETE ${PATH}/plan/reports`)).toHaveLength(1)
    expect(host.find('day-reported').exists()).toBe(false)
  })
})
