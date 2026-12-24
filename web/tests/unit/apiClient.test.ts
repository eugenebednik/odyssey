import { afterEach, describe, expect, it, vi } from 'vitest'
import { computed } from 'vue'
import { ApiClient, ApiError, canRetry, describeError, filenameFromDisposition } from '~/lib/apiClient'
import { stopRequest } from '~/lib/dayPlan'
import { answerPlan, ART, DATE, MARKET, SOHO } from '../fixtures'

type Call = { url: string; init: RequestInit }

function json(status: number, body: unknown, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } })
}

const session = (token = 'tok-1', expiresAt = '2026-09-20T15:20:00Z') => json(201, { token, tokenType: 'Bearer', expiresAt })

function setup(responses: (Response | Error)[], now = Date.parse('2026-09-20T14:20:00Z'), store?: { read: () => string | null, write: (token: string | null) => void }) {
  const calls: Call[] = []
  const fetchMock = vi.fn(async (url: string | URL | Request, init?: RequestInit) => {
    calls.push({ url: String(url), init: init ?? {} })
    const next = responses.shift()
    if (!next) throw new Error('unexpected fetch')
    if (next instanceof Error) throw next
    return next
  })
  const clock = { now }
  const client = new ApiClient({ baseUrl: 'http://api.test/', fetch: fetchMock as unknown as typeof fetch, now: () => clock.now, store })
  return { client, calls, clock }
}

/** A client whose visit starts signed in: the token of an earlier visit is in the store. */
function signedIn(responses: (Response | Error)[]) {
  let stored: string | null = 'account-token'
  return setup(responses, undefined, { read: () => stored, write: (token) => { stored = token } })
}

const auth = (call: Call) => (call.init.headers as Record<string, string>).Authorization

describe('ApiClient', () => {
  it('fetches a session first, then sends the bearer token', async () => {
    const { client, calls } = setup([session(), json(200, { results: [{ label: 'Alfama · Lisbon', lat: 1, lng: 2 }] })])
    const out = await client.searchLocations('Lisbon')

    expect(out.results[0]?.label).toBe('Alfama · Lisbon')
    expect(calls.map((c) => c.url)).toEqual(['http://api.test/v1/session', 'http://api.test/v1/locations/search'])
    expect(JSON.parse(calls[0]!.init.body as string)).toEqual({ client: 'web' })
    expect(auth(calls[0]!)).toBeUndefined()
    expect(auth(calls[1]!)).toBe('Bearer tok-1')
    expect(calls[1]!.init.method).toBe('POST')
    expect(calls[1]!.init.credentials).toBe('omit')
    expect(JSON.parse(calls[1]!.init.body as string)).toEqual({ query: 'Lisbon' })
  })

  it('reuses the token across calls and keeps coordinates out of the URL', async () => {
    const { client, calls } = setup([session(), json(200, { location: { label: 'x', lat: 1, lng: 2 } }), json(200, { weather: null, daylight: null, timeZone: null })])
    await client.reverseLocation({ lat: 38.7, lng: -9.1 })
    await client.context({ lat: 38.7, lng: -9.1 }, '2026-09-20T14:20')

    expect(calls).toHaveLength(3)
    expect(calls.every((c) => !c.url.includes('38.7'))).toBe(true)
    expect(JSON.parse(calls[2]!.init.body as string)).toEqual({ location: { lat: 38.7, lng: -9.1 }, localTime: '2026-09-20T14:20' })
  })

  it('shares one session request between concurrent calls', async () => {
    const { client, calls } = setup([session(), json(200, { results: [] }), json(200, { results: [] })])
    await Promise.all([client.searchLocations('a'), client.searchLocations('b')])
    expect(calls.filter((c) => c.url.endsWith('/v1/session'))).toHaveLength(1)
  })

  it('renews the token ahead of its expiry', async () => {
    const { client, calls, clock } = setup([session('tok-1', '2026-09-20T14:30:00Z'), json(200, { results: [] }), session('tok-2'), json(200, { results: [] })])
    await client.searchLocations('a')
    clock.now = Date.parse('2026-09-20T14:29:45Z') // inside the 30s skew
    await client.searchLocations('b')
    expect(auth(calls[3]!)).toBe('Bearer tok-2')
  })

  it.each(['token_expired', 'unauthenticated'])('on 401 %s gets a new session and retries once', async (code) => {
    const { client, calls } = setup([
      session('old'),
      json(401, { error: { code, message: 'nope' } }),
      session('new'),
      json(200, { results: [] }),
    ])
    await expect(client.searchLocations('Porto')).resolves.toEqual({ results: [] })
    expect(calls.map((c) => c.url.replace('http://api.test', ''))).toEqual(['/v1/session', '/v1/locations/search', '/v1/session', '/v1/locations/search'])
    expect(auth(calls[3]!)).toBe('Bearer new')
  })

  it('gives up after a single retry', async () => {
    const { client, calls } = setup([
      session('a'),
      json(401, { error: { code: 'token_expired', message: 'x' } }),
      session('b'),
      json(401, { error: { code: 'unauthenticated', message: 'still no' } }),
    ])
    await expect(client.searchLocations('Porto')).rejects.toMatchObject({ code: 'unauthenticated', status: 401 })
    expect(calls).toHaveLength(4)
  })

  it('maps the error envelope, including validation details and Retry-After', async () => {
    const a = setup([session(), json(422, { error: { code: 'validation_failed', message: 'The given data was invalid.', details: { 'radius.value': ['Too large.'] } } })])
    const invalid = await a.client.searchLocations('x').catch((e: unknown) => e)
    expect(invalid).toBeInstanceOf(ApiError)
    expect(invalid).toMatchObject({ code: 'validation_failed', status: 422, details: { 'radius.value': ['Too large.'] } })

    const b = setup([session(), json(429, { error: { code: 'rate_limited', message: 'Slow down' } }, { 'Retry-After': '17' })])
    await expect(b.client.searchLocations('x')).rejects.toMatchObject({ code: 'rate_limited', retryAfter: 17 })
  })

  it('does not retry non-auth errors', async () => {
    const { client, calls } = setup([session(), json(502, { error: { code: 'upstream_failed', message: 'Google down' } })])
    await expect(client.searchLocations('x')).rejects.toMatchObject({ code: 'upstream_failed', status: 502 })
    expect(calls).toHaveLength(2)
  })

  it('survives non-JSON error bodies and network failures', async () => {
    const a = setup([session(), new Response('<html>bad gateway</html>', { status: 500 })])
    await expect(a.client.searchLocations('x')).rejects.toMatchObject({ code: 'server_error', status: 500 })

    const b = setup([new TypeError('Failed to fetch')])
    await expect(b.client.searchLocations('x')).rejects.toMatchObject({ code: 'network_error', status: 0 })
  })
})

describe('which sign-in providers the deployment has', () => {
  const withProviders = (token = 'tok-1') =>
    json(201, { token, tokenType: 'Bearer', expiresAt: '2026-09-20T15:20:00Z', signInProviders: ['google'] })

  const paths = (calls: Call[]) => calls.map((c) => c.url.replace('http://api.test', ''))

  it('learns them from the session of an ordinary visit', async () => {
    const { client, calls } = setup([withProviders(), json(200, { results: [] })])
    expect(client.signInProviders).toEqual([])

    await client.searchLocations('Lisbon')

    expect(client.signInProviders).toEqual(['google'])
    // Already known: asking again costs no request.
    expect(await client.loadSignInProviders()).toEqual(['google'])
    expect(paths(calls)).toEqual(['/v1/session', '/v1/locations/search'])
  })

  // The bug this guards: signed in, every call carries the account token and no session is ever
  // asked for, so the list stayed empty and signing out said that signing in is not set up.
  it('a visit that starts signed in never learns them from its own calls', async () => {
    const { client, calls } = signedIn([json(200, { trips: [] })])

    await client.myTrips()

    expect(paths(calls)).toEqual(['/v1/trips'])
    expect(auth(calls[0]!)).toBe('Bearer account-token')
    expect(client.signInProviders).toEqual([])
  })

  it('asks for them when the visit starts signed in, and stays signed in', async () => {
    const { client, calls } = signedIn([withProviders('anonymous'), json(200, { trips: [] })])

    expect(await client.loadSignInProviders()).toEqual(['google'])
    expect(client.signInProviders).toEqual(['google'])
    expect(client.isSignedIn).toBe(true)

    // The session request carries no token, and later calls still carry the account's.
    await client.myTrips()
    expect(paths(calls)).toEqual(['/v1/session', '/v1/trips'])
    expect(auth(calls[0]!)).toBeUndefined()
    expect(auth(calls[1]!)).toBe('Bearer account-token')
  })

  // 401 is also how the API says "that is not your trip". It used to cost the person their
  // sign-in: opening a trip with an old pass signed them out.
  it('a trip pass that is no longer good does not sign anybody out', async () => {
    const { client, calls } = signedIn([json(401, { error: { code: 'not_a_member', message: 'That trip pass is not valid any more.' } })])

    await expect(client.trip('K7M2PQ4T', 'old-pass')).rejects.toMatchObject({ code: 'not_a_member', status: 401 })

    expect(client.isSignedIn).toBe(true)
    expect(paths(calls)).toEqual(['/v1/trips/K7M2PQ4T'])
  })

  it('a sign-in that has run out is gone from the screen at once, whatever was asked', async () => {
    const { client } = signedIn([json(401, { error: { code: 'token_expired', message: 'x' } }), withProviders('anonymous'), json(200, { results: [] })])
    const shown = computed(() => client.isSignedIn)
    expect(shown.value).toBe(true)
    await client.searchLocations('Lisbon')
    expect(shown.value).toBe(false)
  })

  it('an account that is gone does', async () => {
    const gone = () => json(401, { error: { code: 'sign_in_required', message: 'That account no longer exists.' } })
    const { client } = signedIn([gone(), withProviders('anonymous'), gone()])

    await expect(client.me()).rejects.toMatchObject({ code: 'sign_in_required' })

    expect(client.isSignedIn).toBe(false)
  })

  it('a guest who has to sign in is told so at once: another session would not change it', async () => {
    const { client, calls } = setup([withProviders(), json(401, { error: { code: 'sign_in_required', message: 'Sign in first.' } })])

    await expect(client.myTrips()).rejects.toMatchObject({ code: 'sign_in_required' })

    expect(paths(calls)).toEqual(['/v1/session', '/v1/trips'])
  })

  it('asks once, and signing out afterwards reuses that session', async () => {
    const { client, calls } = signedIn([withProviders('anonymous'), json(200, { results: [] })])

    await Promise.all([client.loadSignInProviders(), client.loadSignInProviders()])
    await client.loadSignInProviders()
    client.signOut()
    await client.searchLocations('Lisbon')

    expect(client.signInProviders).toEqual(['google'])
    expect(paths(calls)).toEqual(['/v1/session', '/v1/locations/search'])
    expect(auth(calls[1]!)).toBe('Bearer anonymous')
  })

  it('a deployment with no sign-in is asked once too', async () => {
    const { client, calls } = signedIn([session('anonymous')])

    expect(await client.loadSignInProviders()).toEqual([])
    expect(await client.loadSignInProviders()).toEqual([])

    expect(paths(calls)).toEqual(['/v1/session'])
  })
})

describe('group trips and the account', () => {
  const asked = (call: Call) => [call.init.method, call.url.replace('http://api.test', ''), call.init.body ? JSON.parse(call.init.body as string) : null]

  it('a trip is started with its last day, and the clock that day is on', async () => {
    const { client, calls } = signedIn([json(201, { trip: {}, tripToken: 'pass' }), json(200, { trip: {} })])
    await client.createTrip('Lisbon', '2026-12-28', 'Europe/Lisbon')
    await client.changeLastDay('K7M2PQ4T', 'pass', '2026-12-30', 'Europe/Lisbon')
    expect(calls.map(asked)).toEqual([
      ['POST', '/v1/trips', { name: 'Lisbon', lastDay: '2026-12-28', timeZone: 'Europe/Lisbon' }],
      ['PATCH', '/v1/trips/K7M2PQ4T', { lastDay: '2026-12-30', timeZone: 'Europe/Lisbon' }],
    ])
    expect((calls[1]!.init.headers as Record<string, string>)['X-Trip-Token']).toBe('pass')
  })

  it('an account is deleted with the passes this browser holds, no more than the server takes', async () => {
    const { client, calls } = signedIn([json(200, { deleted: true })])
    await client.deleteAccount(Array.from({ length: 51 }, (_, i) => `pass-${i}`))
    const [method, path, body] = asked(calls[0]!) as [string, string, { tripTokens: string[] }]
    expect([method, path, body.tripTokens.length, auth(calls[0]!)]).toEqual(['DELETE', '/v1/me', 50, 'Bearer account-token'])
    expect(client.isSignedIn).toBe(false)
  })

  it('a deletion is asked for once, and with the sign-in only', async () => {
    // The first try got through and its answer was lost: the account is gone.
    const lost = signedIn([json(401, { error: { code: 'sign_in_required', message: 'x' } })])
    await expect(lost.client.deleteAccount([])).rejects.toMatchObject({ code: 'sign_in_required' })
    expect(lost.calls).toHaveLength(1)
    // It has run out: the account is still there, so this must not read as if it were gone.
    const old = signedIn([json(401, { error: { code: 'token_expired', message: 'x' } })])
    await expect(old.client.deleteAccount([])).rejects.toMatchObject({ code: 'token_expired' })
    expect([old.calls.length, old.client.isSignedIn]).toEqual([1, false])
    await expect(old.client.deleteAccount([])).rejects.toMatchObject({ code: 'token_expired' })
    expect(old.calls).toHaveLength(1)
    // Anything else says nothing about the sign-in.
    const offline = signedIn([new TypeError('Failed to fetch')])
    await expect(offline.client.deleteAccount([])).rejects.toMatchObject({ code: 'network_error' })
    expect(offline.client.isSignedIn).toBe(true)
  })
})

describe('plans', () => {
  const request = {
    origin: { lat: SOHO.lat, lng: SOHO.lng, label: SOHO.label }, localTime: `${DATE}T12:40`, mode: 'walk' as const, timeFormat: '12h' as const,
    stops: [ART, MARKET].map((venue) => stopRequest(venue, `${DATE}T12:40`)),
  }
  const plan = answerPlan(request)
  const pdf = (headers: Record<string, string> = {}) => new Response(new Blob(['%PDF-1.7 fake'], { type: 'application/pdf' }), { status: 200, headers: { 'Content-Type': 'application/pdf', ...headers } })

  it('POST /v1/plans through the normal JSON path', async () => {
    const { client, calls } = setup([session(), json(200, plan)])
    expect(await client.planDay(request)).toEqual(plan)
    expect(calls[1]!.url).toBe('http://api.test/v1/plans')
    expect(JSON.parse(calls[1]!.init.body as string)).toEqual(request)
  })

  it('PDF export: a blob, named from Content-Disposition, sent with the bearer token', async () => {
    const { client, calls } = setup([session(), pdf({ 'Content-Disposition': 'attachment; filename="odyssey-day-plan-2026-09-20.pdf"' })])
    const body = { units: 'imperial' as const, timeFormat: '12h' as const, locationLabel: 'Lisbon', plan }
    const file = await client.planPdf(body)

    expect(file.filename).toBe('odyssey-day-plan-2026-09-20.pdf')
    expect(file.blob.type).toBe('application/pdf')
    expect(await file.blob.text()).toBe('%PDF-1.7 fake')
    expect(calls[1]!.url).toBe('http://api.test/v1/plans/pdf')
    expect(auth(calls[1]!)).toBe('Bearer tok-1')
    expect((calls[1]!.init.headers as Record<string, string>).Accept).toContain('application/pdf')
    expect(JSON.parse(calls[1]!.init.body as string)).toEqual(body) // the plan goes back exactly as received
  })

  it('PDF export: no usable header → the caller falls back to its own name', async () => {
    const { client } = setup([session(), pdf()])
    expect((await client.planPdf({ units: 'metric', locationLabel: 'x', plan })).filename).toBeNull()
  })

  it('PDF export: a 401 gets a fresh session and one retry, like every other call', async () => {
    const { client, calls } = setup([session('old'), json(401, { error: { code: 'token_expired', message: 'x' } }), session('new'), pdf()])
    const file = await client.planPdf({ units: 'metric', locationLabel: 'x', plan })
    expect(file.blob.size).toBeGreaterThan(0)
    expect(calls.map((c) => c.url.replace('http://api.test', ''))).toEqual(['/v1/session', '/v1/plans/pdf', '/v1/session', '/v1/plans/pdf'])
    expect(auth(calls[3]!)).toBe('Bearer new')
  })

  it('PDF export: errors arrive as JSON and become ApiErrors', async () => {
    const { client } = setup([session(), json(422, { error: { code: 'validation_failed', message: 'Bad plan.', details: { 'plan.stops': ['Too many.'] } } })])
    await expect(client.planPdf({ units: 'metric', locationLabel: 'x', plan })).rejects.toMatchObject({ code: 'validation_failed', status: 422 })
  })

  it('a link: the title and the stops, and the address it got', async () => {
    const made = { id: 'K7M2PQ4TXH', shareUrl: 'https://odyssey.example/p/K7M2PQ4TXH', expiresAt: '2027-01-22T17:40:00Z' }
    const { client, calls } = setup([session(), json(201, { sharedPlan: made })])
    const day = { date: DATE, mode: 'walk' as const, timeZone: 'America/New_York', stops: [{ name: 'Market Hall', kind: 'Food hall', lat: 40.7, lng: -74, arrive: '12:45', depart: '13:45' }] }
    expect(await client.sharePlanLink('SoHo, Dec 23', day)).toEqual({ sharedPlan: made })
    expect(calls[1]!.url).toBe('http://api.test/v1/plans/shared')
    expect(calls[1]!.init.method).toBe('POST')
    expect(JSON.parse(calls[1]!.init.body as string)).toEqual({ title: 'SoHo, Dec 23', plan: day })
  })

  it('parses Content-Disposition safely', () => {
    expect(filenameFromDisposition('attachment; filename="odyssey-day-plan-2026-09-20.pdf"')).toBe('odyssey-day-plan-2026-09-20.pdf')
    expect(filenameFromDisposition('attachment; filename=plan.pdf')).toBe('plan.pdf')
    expect(filenameFromDisposition("attachment; filename*=UTF-8''dia%20em%20Lisboa.pdf")).toBe('dia em Lisboa.pdf')
    expect(filenameFromDisposition("attachment; filename=\"a.pdf\"; filename*=UTF-8''b.pdf")).toBe('b.pdf')
    expect(filenameFromDisposition('attachment; filename="../../etc/passwd"')).toBe('passwd')
    expect(filenameFromDisposition('attachment; filename="C:\\Users\\x\\evil.pdf"')).toBe('evil.pdf')
    expect(filenameFromDisposition("attachment; filename*=UTF-8''%E0%A4%A")).toBeNull()
    expect(filenameFromDisposition('attachment')).toBeNull()
    expect(filenameFromDisposition(null)).toBeNull()
  })
})

describe('an answer nobody waits for any more', () => {
  afterEach(() => vi.useRealTimers())

  /** Like the browser's: it ends when its signal says so, also in the middle of the answer. */
  function hanging(where: 'answer' | 'body') {
    const fetchMock = vi.fn((url: string, init: RequestInit) => {
      if (url.endsWith('/v1/session')) return Promise.resolve(session())
      const cut = new Promise<never>((_, reject) => {
        const end = () => reject(new DOMException('Aborted', 'AbortError'))
        if (init.signal!.aborted) end()
        init.signal!.addEventListener('abort', end)
      })
      return where === 'answer' ? cut : Promise.resolve({ ok: true, headers: new Headers(), json: () => cut } as unknown as Response)
    })
    const client = new ApiClient({ baseUrl: 'http://api.test', fetch: fetchMock as unknown as typeof fetch, now: () => Date.parse('2026-09-20T14:20:00Z') })
    return { client, fetchMock }
  }
  const search = { location: { lat: 1, lng: 2 }, localTime: `${DATE}T12:40`, radius: { value: 1.85, unit: 'km' as const }, query: 'museums' }

  it.each(['answer', 'body'] as const)('is stopped by whoever asked, while waiting for the %s', async (where) => {
    const { client, fetchMock } = hanging(where)
    const controller = new AbortController()
    const outcome = expect(client.searchVenues(search, controller.signal)).rejects.toMatchObject({ code: 'aborted', status: 0 })
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2))
    controller.abort()
    await outcome
    // Stopped before it began: the answer is the same.
    await expect(client.searchVenues(search, controller.signal)).rejects.toMatchObject({ code: 'aborted' })
  })

  it.each(['answer', 'body'] as const)('ends by itself when the %s takes too long, and says so', async (where) => {
    vi.useFakeTimers()
    const outcome = expect(hanging(where).client.context({ lat: 1, lng: 2 }, `${DATE}T12:40`)).rejects.toMatchObject({ code: 'timeout', status: 0 })
    await vi.advanceTimersByTimeAsync(15_000)
    await outcome
  })

  it('a search may take longer: it asks a language model first', async () => {
    vi.useFakeTimers()
    const failed = vi.fn()
    void hanging('answer').client.searchVenues(search).catch(failed)
    await vi.advanceTimersByTimeAsync(34_000)
    expect(failed).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1_500)
    expect(failed).toHaveBeenCalledWith(expect.objectContaining({ code: 'timeout' }))
  })

  it('waking the API early costs nothing when it does not answer', async () => {
    const { client } = setup([new TypeError('Failed to fetch')])
    await expect(client.warmUp()).resolves.toBeUndefined()
  })
})

describe('whether an invite still leads anywhere', () => {
  const path = 'http://api.test/v1/trips/K7M2PQ4T/open'

  it('asks with a GET and says yes', async () => {
    const { client, calls } = setup([session(), json(200, { open: true })])
    expect(await client.tripIsOpen('K7M2PQ4T')).toBe(true)
    expect([calls[1]!.url, calls[1]!.init.method]).toEqual([path, 'GET'])
  })

  it('no is not an error; not knowing is', async () => {
    for (const [status, code] of [[404, 'trip_not_found'], [410, 'trip_ended']] as const) {
      const { client } = setup([session(), json(status, { error: { code, message: 'x' } })])
      expect(await client.tripIsOpen('K7M2PQ4T')).toBe(false)
    }
    const { client } = setup([session(), new TypeError('Failed to fetch')])
    await expect(client.tripIsOpen('K7M2PQ4T')).rejects.toMatchObject({ code: 'network_error' })
  })
})

describe('canRetry', () => {
  const error = (code: string, status: number) => new ApiError({ code, status, message: 'x' })

  it('is for trouble that passes by itself', () => {
    for (const passing of [error('network_error', 0), error('rate_limited', 429), error('upstream_failed', 502), error('server_error', 500)]) {
      expect(canRetry(passing)).toBe(true)
    }
    for (const lasting of [error('validation_failed', 422), error('trip_ended', 410), error('not_a_member', 401), error('sign_in_unavailable', 503), new TypeError('x is undefined')]) {
      expect(canRetry(lasting)).toBe(false)
    }
  })
})

describe('describeError', () => {
  it('turns errors into quiet, non-technical copy', () => {
    expect(describeError(new ApiError({ code: 'rate_limited', status: 429, message: 'x', retryAfter: 9 })).message).toBe('That was a lot at once. Try again in 9 seconds.')
    expect(describeError(new ApiError({ code: 'location_not_found', status: 404, message: 'x' })).label).toBe('Not found')
    expect(describeError(new ApiError({ code: 'validation_failed', status: 422, message: 'Invalid.', details: { query: ['Too long.'] } })).message).toBe('Too long.')
    expect(describeError(new ApiError({ code: 'network_error', status: 0, message: 'x' })).message).toBe('You seem to be offline.')
    expect(describeError(new ApiError({ code: 'timeout', status: 0, message: 'x' })).message).toBe('It took too long.')
    expect(describeError(new ApiError({ code: 'upstream_failed', status: 502, message: 'x' })).label).toBe('Service unavailable')
  })

  it('never leaks server internals for unknown errors', () => {
    const out = describeError(new ApiError({ code: 'server_error', status: 500, message: 'SQLSTATE[HY000] secret' }))
    expect(out.message).not.toContain('SQLSTATE')
    expect(describeError(new Error('boom')).label).toBe('Something went wrong')
  })
})

describe('what an error actually tells the person', () => {
  const describe_ = (code: string, message: string) =>
    describeError(new ApiError({ code, status: 409, message }))

  // Every group-trip code used to land in the default branch, so an expired link and a full
  // trip both read "Please try again." — which says nothing and suggests a retry that cannot work.
  it('names the group-trip failures', () => {
    expect(describe_('trip_not_found', 'x').message).toBe("This invite doesn't work any more.")
    // Not that the host ended it: it may have been over.
    expect(describe_('trip_ended', 'x').message).toBe('This trip has ended.')
    expect(describe_('token_expired', 'x').message).toContain('Sign in again')
    expect(describe_('not_a_member', 'x').message).toContain('invite link')
    expect(describe_('not_the_host', 'x').message).toContain('started this trip')
    expect(describe_('trip_full', 'x').message).toBe('This trip is full. Ask your friend to make room.')
  })

  // An unrecognised code still beats a shrug: the API writes its messages for people.
  it('passes through the API\'s own message rather than shrugging', () => {
    expect(describe_('some_new_code', 'You host as many trips as an account can hold.').message)
      .toBe('You host as many trips as an account can hold.')
  })

  it('falls back only when there is genuinely nothing to say', () => {
    expect(describe_('some_new_code', '   ').message).toBe('Please try again.')
  })

  // A 5xx can carry a driver error or a stack frame. Whatever the server said, it is not shown
  // — but it still says whose problem it is, rather than "try again" and nothing else.
  it('never repeats a server-side failure back to the person', () => {
    const out = describeError(new ApiError({ code: 'unknown_5xx', status: 503, message: 'SQLSTATE[HY000] connection refused' }))

    expect(out.message).not.toContain('SQLSTATE')
    expect(out.message).toContain('on our side')
  })

  // A fault in our own code is not something a retry fixes, and telling someone to try again
  // invites them to repeat something that will fail identically.
  it('does not dress a bug in our code as a transient glitch', () => {
    const out = describeError(new TypeError('x.map is not a function'))

    expect(out.message).toContain('Reloading')
    expect(out.message).not.toContain('Please try again.')
  })
})
