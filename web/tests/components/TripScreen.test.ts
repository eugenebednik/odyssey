import { describe, expect, it, vi } from 'vitest'
import PlannerScreen from '~/components/PlannerScreen.vue'
import TripScreen from '~/components/TripScreen.vue'
import { makeMember, SOHO } from '../fixtures'
import { failure, focused, glowing, NEVER, openPage, words, type Page, type PageOptions } from './page'
import { asGuest, asHost, at, CODE, HOST, openTrip, PATH, planOf, read, SAM, STOPS } from './tripPage'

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
      + 'Your name, so the others know who joined Join the trip Nobody sees where you are unless you turn that on inside.')
    expect(glowing(page)).toEqual(['Join the trip'])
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
    expect(read(page.find('join'))).toBe('Join the trip')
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
    expect(page.view.findAll('.ody-trip-out button').map(words)).toEqual(['Plan a day of my own', 'Leave the trip'])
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

  it('takes the way and the button away with the day, and says who did not', async () => {
    const page = await openTrip(asGuest())
    page.answers[PATH] = { trip: asGuest({ sharedPlan: null }) }
    document.dispatchEvent(new Event('visibilitychange'))
    await page.settle()
    expect(read(page.find('message'))).toBe('The day was taken off the trip.')
    expect(page.find('main').exists()).toBe(false)
    expect(read(page.find('card'))).toContain('No plan yet')
  })

  it('shows somebody on the map, and everybody once there are two', async () => {
    const one = await openTrip(asGuest({ members: [{ ...HOST, position: at(40.72, -74) }, SAM] }))
    expect(one.view.findAll('[data-test=person] button').map(words)).toEqual(['AAna, started the tripOn the mapShow'])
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
    expect(read(page.find('switch'))).toBe("You're on the map The others see you while this page is open.")
    expect(page.find('switch').attributes('aria-checked')).toBe('true')
    expect(page.planner.announcement).toBe("You're on the map. The others see you while this page is open.")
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
    document.dispatchEvent(new Event('visibilitychange'))
    await page.settle()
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
