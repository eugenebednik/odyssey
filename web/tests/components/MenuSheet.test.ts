import { describe, expect, it, vi } from 'vitest'
import PlannerScreen from '~/components/PlannerScreen.vue'
import { ANA, LISBON_ZONE, makeContext, makeTrip } from '../fixtures'
import { failure, focused, glowing, openPage, withList, words, type Page, type PageOptions } from './page'
import { asGuest, asHost, CODE, openTrip, PATH } from './tripPage'

const SIGNED_IN = { 'odyssey.auth': 'signed-in' }
const signIn = { '/v1/auth/sign-in': { token: 'signed-in', account: ANA } }
const open = async (options: PageOptions = {}) => {
  const page = await openPage(PlannerScreen, options)
  await page.press('menu')
  return page
}
const headings = (page: Page) => page.find('sheet').findAll('h2, h3').map(words)
/** Two places picked, and the day of them. */
const withDay = async (options: PageOptions = {}) => {
  const page = await withList(await openPage(PlannerScreen, options))
  await page.press('add', 0)
  await page.press('add', 1)
  await page.press('main')
  return page
}

describe('the menu', () => {
  it('holds what is needed once or never, and nothing in it glows', async () => {
    const page = await open()
    expect(headings(page)).toEqual(['Menu', 'Sign in', 'Units and clock', 'About Odyssey'])
    expect(words(page.find('menu-sign-in'))).toBe('Sign inOnly needed to start a group trip.Sign in with AppleSign in with Google')
    expect(page.view.findAll('[data-test=menu-page]').map((a) => [words(a), a.attributes('href')])).toEqual([['How it works', '/about'], ['Privacy', '/privacy'], ['Cookies', '/cookies'], ['Terms', '/legal']])
    expect(glowing(page)).toEqual([])
  })

  it('changes how things are shown at once, and says which is chosen', async () => {
    const page = await open()
    const pressed = (name: string) => page.find(`setting-${name}`).findAll('button').map((b) => [words(b), b.attributes('aria-pressed')])
    expect(pressed('distance')).toEqual([['Miles', 'true'], ['Km', 'false']])
    expect(pressed('clock')).toEqual([['1:30 PM', 'true'], ['13:30', 'false']])
    await page.find('setting-distance').findAll('button')[1]!.trigger('click')
    await page.find('setting-temperature').findAll('button')[1]!.trigger('click')
    await page.find('setting-clock').findAll('button')[1]!.trigger('click')
    expect(pressed('distance')).toEqual([['Miles', 'false'], ['Km', 'true']])
    expect(page.planner).toMatchObject({ units: 'metric', temperatureUnit: 'c', timeFormat: '24h' })
    expect(page.find('sheet').exists()).toBe(true)
  })

  it('gives its place in the history to the page it leads to', async () => {
    const page = await open()
    const before = window.history.length
    await page.view.findAll('[data-test=menu-page]')[1]!.trigger('click')
    await page.settle()
    expect(window.location.pathname).toBe('/privacy')
    expect(window.history.length).toBe(before)
    expect(page.planner.sheet).toBeNull()
  })

  it('leaves a link alone that is opened in a tab of its own', async () => {
    const page = await open()
    const press = new MouseEvent('click', { metaKey: true, bubbles: true, cancelable: true })
    page.find('menu-page').element.dispatchEvent(press)
    await page.settle()
    // The browser does what it does with a link, and the menu stays.
    expect(press.defaultPrevented).toBe(false)
    expect(page.find('sheet').exists()).toBe(true)
  })

  it('says how long the day is kept, and clears it', async () => {
    const page = await withDay()
    await page.press('menu')
    expect(words(page.find('menu-day'))).toBe('Your day Kept in this browser until Dec 24. Clear my day')
    await page.press('menu-clear-day')
    expect(page.find('sheet').exists()).toBe(false)
    expect(page.planner.day).toBeNull()
    expect(words(page.find('message'))).toBe('Your day is cleared.Undo')
  })
})

describe('the account', () => {
  it('takes the place of the two buttons once somebody has signed in, and has the focus', async () => {
    const page = await open({ answers: signIn })
    await page.press('sign-in-apple')
    expect(words(page.find('menu-account'))).toBe('Your accountAna, signed in with AppleSign outDelete my account')
    expect(page.find('menu-sign-in').exists()).toBe(false)
    expect(page.planner.announcement).toBe('You are signed in as Ana.')
    await focused('Your account')
  })

  it('says it when signing in did not work', async () => {
    const page = await open({ answers: { '/v1/auth/sign-in': new Error('offline') } })
    await page.press('sign-in-google')
    expect(words(page.find('sign-in-wrong'))).toContain('You seem to be offline.')
    await page.press('close')
    expect(page.find('message').exists()).toBe(false)
    await page.press('menu')
    expect(page.find('sign-in-wrong').exists()).toBe(false)
  })

  it('signs out, and the day goes as well, which it says first', async () => {
    const page = await withDay({ stored: SIGNED_IN })
    await page.press('menu')
    expect(words(page.find('menu-account'))).toContain('Sign outThis also clears the day kept in this browser.')
    await page.press('sign-out')
    expect(page.trips.account).toBeNull()
    expect(page.planner.day).toBeNull()
    expect(page.planner.screen).toBe('say')
    expect(localStorage.getItem('odyssey.auth')).toBeNull()
    expect(words(page.find('message'))).toBe('You are signed out.')
  })

  it('leaves the page of a trip on signing out, and says that the trip is closed here', async () => {
    const page = await openTrip(asHost())
    await page.press('menu')
    await page.press('sign-out')
    await vi.waitFor(() => expect(window.location.pathname).toBe('/'))
    expect(page.planner.message?.text).toBe('You are signed out. Your group trip is closed in this browser.')
    expect(localStorage.getItem(`odyssey.trip.${CODE}`)).toBeNull()
  })

  it('is deleted after one question, with the safe answer first', async () => {
    const page = await open({ stored: SIGNED_IN })
    await page.press('delete-account')
    await focused('Delete your account?')
    expect(words(page.find('sheet'))).toBe("Delete your account?Your account and the trips you started are deleted at once, and you leave the trips you joined. This can't be undone.Keep my accountDelete it")
    expect(glowing(page)).toEqual([])
    await page.press('keep-account')
    expect(page.asked.map((a) => a.what)).not.toContain('DELETE /v1/me')
    await page.press('menu')
    await page.press('delete-account')
    await page.press('delete-it')
    expect(page.asked.map((a) => a.what)).toContain('DELETE /v1/me')
    expect(page.find('sheet').exists()).toBe(false)
    expect(words(page.find('message'))).toBe('Your account is deleted.')
  })

  it('can be signed out of while nobody could be asked whose it is, and is asked for again', async () => {
    const page = await open({ stored: SIGNED_IN, answers: { '/v1/me': new Error('offline') } })
    expect(words(page.find('menu-account'))).toBe('Your accountYou are signed in.Sign out')
    expect(page.find('menu-sign-in').exists()).toBe(false)
    await page.press('close')
    page.answers['/v1/me'] = { account: ANA }
    await page.press('menu')
    expect(words(page.find('menu-account'))).toBe('Your accountAna, signed in with AppleSign outDelete my account')
    await page.press('sign-out')
    expect(localStorage.getItem('odyssey.auth')).toBeNull()
  })

  it('takes the passes of this browser along when it is deleted, and an account that is gone already is deleted', async () => {
    const page = await open({ stored: { ...SIGNED_IN, [`odyssey.trip.${CODE}`]: 'pass' } })
    await page.press('delete-account')
    page.answers['/v1/me'] = failure(401, 'sign_in_required')
    await page.press('delete-it')
    expect(page.asked.find((a) => a.what === 'DELETE /v1/me')?.body).toEqual({ tripTokens: ['pass'] })
    expect(words(page.find('message'))).toBe('Your account is deleted.')
    expect([localStorage.getItem('odyssey.auth'), localStorage.getItem(`odyssey.trip.${CODE}`)]).toEqual([null, null])
  })

  it('is still there when that did not work, and says so', async () => {
    const page = await open({ stored: SIGNED_IN })
    await page.press('delete-account')
    page.answers['/v1/me'] = new Error('offline')
    await page.press('delete-it')
    expect(words(page.find('delete-wrong'))).toBe('Your account is still there. You seem to be offline.')
    expect(page.trips.account).not.toBeNull()
  })
})

describe('group trips in the menu', () => {
  const MINE = makeTrip({ name: 'Lisbon weekend' })

  it('lead to their page', async () => {
    const page = await open({ stored: SIGNED_IN, answers: { '/v1/trips': { trips: [MINE] }, [PATH]: { trip: MINE } } })
    expect(headings(page)[1]).toBe('Your group trips')
    expect(words(page.find('menu-trip'))).toBe('Lisbon weekend1 person, until Jan 22')
    await page.press('menu-trip')
    expect(window.location.pathname).toBe(`/t/${CODE}`)
    expect(page.planner.sheet).toBeNull()
  })

  it('say how long they go on, or that they are over', async () => {
    const trips = [makeTrip({ ...MINE, lastDay: '2026-12-28' }), makeTrip({ code: 'ABCDEFGH', name: 'Porto', over: true })]
    const page = await open({ stored: SIGNED_IN, answers: { '/v1/trips': { trips } } })
    expect(page.view.findAll('[data-test=menu-trip]').map(words)).toEqual(['Lisbon weekend1 person, until Dec 28', 'PortoOver'])
  })

  it('theMenuShowsTheTripAsItIs', async () => {
    const page = await open({ stored: SIGNED_IN, answers: { '/v1/trips': { trips: [MINE] } } })
    const asked = () => page.asked.filter((a) => a.what === 'GET /v1/trips').length
    expect(words(page.find('menu-trip'))).toBe('Lisbon weekend1 person, until Jan 22')
    const before = asked()
    await page.press('close')
    // Changed since, on another device.
    page.answers['/v1/trips'] = { trips: [{ ...MINE, name: 'Lisbon, a week', over: true }] }
    await page.press('menu')
    expect([asked(), words(page.find('menu-trip'))]).toEqual([before + 1, 'Lisbon, a weekOver'])
  })

  it('do not name the one that is on screen under it', async () => {
    const page = await openTrip(asGuest())
    await page.press('menu')
    expect(page.find('menu-trips').exists()).toBe(false)
  })

  it('name the ones this browser is in and that go on, also without an account', async () => {
    const known = [{ code: 'ABCDEFGH', name: 'Porto', endsAt: '2026-12-29T00:00:00Z' }, { code: 'OVEROVER', name: 'Lisbon', endsAt: '2026-12-20T00:00:00Z' }]
    const page = await openTrip(asGuest(), { stored: { [`odyssey.trip.${CODE}`]: 'pass', 'odyssey.trip.ABCDEFGH': 'pass-2', 'odyssey.open-trip': JSON.stringify(known) }, answers: { '/v1/trips/ABCDEFGH': { trip: asGuest({ code: 'ABCDEFGH', name: 'Porto' }) } } })
    await page.press('menu')
    expect(headings(page)[1]).toBe('Your group trips')
    expect(page.view.findAll('[data-test=menu-also-in]').map(words)).toEqual(["PortoYou're in this trip."])
    await page.press('menu-also-in')
    expect(window.location.pathname).toBe('/t/ABCDEFGH')
  })

  it('name the one that was left, to join it again', async () => {
    const page = await open({ stored: { 'odyssey.left-trip': JSON.stringify({ code: CODE, name: 'SoHo, Dec 23' }) }, answers: { [`${PATH}/open`]: failure(404, 'trip_not_found') } })
    expect(words(page.find('menu-left'))).toBe('SoHo, Dec 23You left this trip. You can join again.')
  })
})

describe('"Go together as a group"', () => {
  const start = { ...signIn, '/v1/trips': ((body: { name?: string } | null) => (body?.name ? { trip: asHost({ name: body.name, sharedPlan: null }), tripToken: 'pass' } : { trips: [] })) as unknown, [`${PATH}/plan`]: { trip: asHost() } }

  it('signs in, asks for a name that is filled in already, and opens the trip', async () => {
    const page = await withDay({ answers: start })
    await page.press('share')
    await page.press('go-together')
    expect(words(page.find('sheet'))).toBe('Sign in to start the tripOnly the person who starts a trip signs in. Your day stays right here.Sign in with AppleSign in with GoogleI keep your name and email for the account.')
    await page.press('sign-in-apple')
    await focused('What should we call the trip?')
    expect(words(page.find('sheet'))).toBe('What should we call the trip?Your friends see this name.Last dayGoing for several days? Choose the last one. After it, nobody is shown on the map.Agree and start the trip By starting it you agree to the Terms: be kind, and use a name the others know.')
    expect((page.find('trip-name').element as HTMLInputElement).value).toBe('A day out, Dec 23')
    await page.view.get('#ody-trip-form').trigger('submit')
    await page.settle()
    expect(window.location.pathname).toBe(`/t/${CODE}`)
    const put = page.asked.find((a) => a.what === `PUT ${PATH}/plan`)!.body as { title: string; plan: { stops: { name: string }[] } }
    expect(put.plan.stops).toHaveLength(2)
    // Where the day starts is nobody's business; when it does is a time and says no place.
    expect(Object.keys(put.plan).sort()).toEqual(['date', 'mode', 'startTime', 'stops', 'timeZone'])
    expect(JSON.stringify(put)).not.toContain('origin')
  })

  it('startingATripWaitsForTheClockThere', async () => {
    const posts = (page: Page) => page.asked.filter((a) => a.what === 'POST /v1/trips').map((a) => a.body)
    const pressed = async () => {
      localStorage.clear()
      const page = await withDay({ stored: SIGNED_IN, answers: { ...start, '/v1/context': makeContext({ timeZone: null }) } })
      await page.press('share')
      await page.press('go-together')
      let know!: (answer: unknown) => void
      page.answers['/v1/context'] = new Promise((resolve) => (know = resolve))
      for (let press = 0; press < 2; press++) await page.view.get('#ody-trip-form').trigger('submit')
      await page.settle()
      expect([words(page.find('trip-start')), page.find('trip-start').attributes('aria-disabled'), posts(page)]).toEqual(['Starting the trip…', 'true', []])
      return { page, know }
    }
    const { page, know } = await pressed()
    know(makeContext({ timeZone: LISBON_ZONE }))
    await page.settle()
    expect(posts(page)).toEqual([{ name: 'A day out, Dec 23', lastDay: '2026-12-23', timeZone: LISBON_ZONE }])
    expect(page.asked.find((a) => a.what === `PUT ${PATH}/plan`)?.body).toMatchObject({ plan: { timeZone: LISBON_ZONE } })

    // There it is the day after already, and the day planned here is over: the trip cannot end before it begins.
    const far = await pressed()
    far.know(makeContext({ timeZone: 'Asia/Tokyo' }))
    await far.page.settle()
    expect(posts(far.page)).toMatchObject([{ lastDay: '2026-12-24', timeZone: 'Asia/Tokyo' }])

    // Closed meanwhile: they have thought better of it.
    const closed = await pressed()
    await closed.page.press('close')
    closed.know(makeContext({ timeZone: LISBON_ZONE }))
    await closed.page.settle()
    expect(posts(closed.page)).toEqual([])
  })

  it('takes the suggested name when the field was emptied', async () => {
    const page = await withDay({ stored: SIGNED_IN, answers: start })
    await page.press('share')
    await page.press('go-together')
    await page.find('trip-name').setValue('  ')
    await page.view.get('#ody-trip-form').trigger('submit')
    await page.settle()
    expect(page.asked.find((a) => a.what === 'POST /v1/trips')?.body).toEqual({ name: 'A day out, Dec 23', lastDay: '2026-12-23', timeZone: 'America/New_York' })
  })

  it('asks for the last day, which is the first one unless somebody chooses another', async () => {
    const page = await withDay({ stored: SIGNED_IN, answers: start })
    await page.press('share')
    await page.press('go-together')
    const field = page.find('last-day-field')
    expect(field.attributes()).toMatchObject({ min: '2026-12-23', max: '2027-12-23' })
    expect((field.element as HTMLInputElement).value).toBe('2026-12-23')
    await field.setValue('')
    await page.view.get('#ody-trip-form').trigger('submit')
    await page.settle()
    expect(words(page.find('last-day-wrong'))).toBe('Choose Wed, Dec 23 or a later day, at most a year ahead.')
    expect(page.asked.some((a) => a.what === 'POST /v1/trips')).toBe(false)
    await field.setValue('2026-12-28')
    await page.view.get('#ody-trip-form').trigger('submit')
    await page.settle()
    expect(page.asked.find((a) => a.what === 'POST /v1/trips')?.body).toMatchObject({ lastDay: '2026-12-28' })
  })

  it('stays, with the name as it was typed, when it did not work', async () => {
    const page = await withDay({ stored: SIGNED_IN, answers: { '/v1/trips': ((body: unknown) => (body ? new Error('offline') : { trips: [] })) as unknown } })
    await page.press('share')
    await page.press('go-together')
    await page.find('trip-name').setValue('Museum day')
    await page.view.get('#ody-trip-form').trigger('submit')
    await page.settle()
    expect(words(page.find('trip-wrong'))).toBe("I couldn't start the trip. You seem to be offline.")
    expect((page.find('trip-name').element as HTMLInputElement).value).toBe('Museum day')
    expect(words(page.find('trip-start'))).toBe('Agree and start the trip')
  })
})

describe('deleting an account that came from Apple', () => {
  /** An answer of Apple's to whoever asked last, with a code; or an error by its name. */
  const apple = (error?: string) => {
    let asked: { state?: string; nonce?: string } = {}
    const init = vi.fn((config: typeof asked) => void (asked = config))
    vi.stubGlobal('AppleID', { auth: { init, signIn: async () => {
      if (error) throw { error }
      return { authorization: { code: 'code-1', state: asked.state, id_token: `h.${btoa(JSON.stringify({ nonce: asked.nonce }))}.s` } }
    } } })
    return init
  }
  const opened = async (deleted: unknown = { deleted: true, signInEnded: true }) => {
    let gone = false
    const page = await open({ stored: SIGNED_IN, appleServicesId: 'com.example.web' })
    page.answers['/v1/me'] = () => (gone ? deleted : { account: ANA, confirmsWithApple: true })
    await page.press('close')
    page.trips.account = null
    await page.press('menu')
    await page.settle()
    await page.press('delete-account')
    gone = true
    return page
  }
  const sent = (page: Page) => page.asked.filter((a) => a.what === 'DELETE /v1/me').map((a) => a.body as { apple?: unknown })

  it('asks Apple first, says so, and sends what comes of it', async () => {
    const init = apple()
    const page = await opened()
    expect(words(page.find('apple-asks'))).toBe("Apple asks you first whether it's you.")
    await page.press('delete-it')
    await page.settle()
    expect(init).toHaveBeenCalledOnce()
    expect(sent(page)).toMatchObject([{ apple: { authorizationCode: 'code-1', identityToken: expect.stringMatching(/^h\./) } }])
    expect(words(page.find('message'))).toBe('Your account is deleted.')
  })

  it('deletes nothing when Apple’s window is closed or blocked', async () => {
    apple('popup_closed_by_user')
    const page = await opened()
    await page.press('delete-it')
    await page.settle()
    expect(sent(page)).toEqual([])
    expect(page.find('delete-wrong').exists()).toBe(false)
    expect(words(page.find('delete-it'))).toBe('Delete it')
    apple('popup_blocked_by_browser')
    await page.press('delete-it')
    await page.settle()
    expect(sent(page)).toEqual([])
    expect(words(page.find('delete-wrong'))).toBe('Your account is still there. Your browser blocked the Apple sign-in window. Allow pop-ups for this site and try again.')
  })

  it('says where to take Odyssey off the list when Apple did not do it', async () => {
    apple()
    const shown = vi.fn()
    vi.stubGlobal('open', shown)
    const page = await opened({ deleted: true, signInEnded: false })
    await page.press('delete-it')
    await page.settle()
    expect(words(page.find('message'))).toBe('Your account is deleted. Apple may still list Odyssey among your apps.Take it off there')
    await page.press('message-action')
    expect(shown).toHaveBeenCalledWith('https://support.apple.com/en-us/102571', '_blank', 'noopener')
  })

  it('is deleted all the same when Apple’s script did not come', async () => {
    const page = await opened({ deleted: true, signInEnded: false })
    await page.press('delete-it')
    await page.settle()
    expect(sent(page)).toHaveLength(1)
    expect(sent(page)[0]).not.toHaveProperty('apple')
  })
})
