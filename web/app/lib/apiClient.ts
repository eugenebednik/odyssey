import { shallowRef } from 'vue'
import type {
  ApiErrorEnvelope,
  AppleConfirmation,
  ContextResponse,
  Coordinates,
  CreatedPlanLink,
  LocationSearchResponse,
  MemberRoute,
  PlanLink,
  PlanPdfRequest,
  PlanRequest,
  PlanResponse,
  ReportReason,
  ReverseLocationResponse,
  SessionResponse,
  SignInResponse,
  TravelTimesRequest,
  TravelTimesResponse,
  Trip,
  TripAnswer,
  TripPlan,
  TripResponse,
  VenueSearchRequest,
  VenueSearchResponse,
} from '~/types/api'

const memberOf = (code: string, id: string) => `/v1/trips/${encodeURIComponent(code)}/members/${encodeURIComponent(id)}`
/** Null = those about the day on the trip. */
const reportsOf = (code: string, id: string | null) => (id === null ? `/v1/trips/${encodeURIComponent(code)}/plan/reports` : `${memberOf(code, id)}/reports`)

export class ApiError extends Error {
  readonly code: string
  readonly status: number
  readonly details?: Record<string, string[]>
  /** Seconds, from `Retry-After` on 429. */
  readonly retryAfter?: number

  constructor(init: { code: string; status: number; message: string; details?: Record<string, string[]>; retryAfter?: number }) {
    super(init.message)
    this.name = 'ApiError'
    this.code = init.code
    this.status = init.status
    this.details = init.details
    this.retryAfter = init.retryAfter
  }

  get isAuth(): boolean {
    return this.status === 401
  }
}

/** Short, human copy for the toast — never echoes server internals. */
export function describeError(err: unknown): { label: string; message: string } {
  if (!(err instanceof ApiError)) {
    // Not an API failure at all: a fault in our own code. Saying "try again" invites someone
    // to repeat something that will fail identically, so it says what it is — and the real
    // error goes to the console, because otherwise it is lost entirely.
    if (typeof console !== 'undefined') console.error('[odyssey] unexpected failure', err)

    return { label: 'Something went wrong', message: 'Odyssey hit an unexpected problem. Reloading the page usually clears it.' }
  }
  switch (err.code) {
    case 'network_error':
      return { label: 'Offline', message: 'You seem to be offline.' }
    case 'timeout':
      return { label: 'Too slow', message: 'It took too long.' }
    case 'rate_limited':
      return {
        label: 'Slow down',
        message: err.retryAfter ? `That was a lot at once. Try again in ${err.retryAfter} seconds.` : 'That was a lot at once. Try again in a moment.',
      }
    case 'location_not_found':
      return { label: 'Not found', message: "I couldn't find that place. Try a city or neighbourhood." }
    case 'validation_failed': {
      const first = err.details ? Object.values(err.details)[0]?.[0] : undefined
      return { label: 'Check your request', message: first ?? err.message }
    }
    case 'upstream_failed':
      return { label: 'Service unavailable', message: 'Venue data is unavailable right now. Try again shortly.' }

    // Group trips and accounts. The API writes these for people to read and they never leak
    // internals, so the useful ones are worth saying rather than flattening.
    case 'trip_ended':
      return { label: 'Trip ended', message: 'This trip has ended.' }
    case 'trip_not_found':
      return { label: 'Trip not found', message: "This invite doesn't work any more." }
    case 'not_a_member':
      return { label: 'Not in this trip', message: 'Open the invite link again to rejoin this trip.' }
    case 'not_the_host':
      return { label: 'Host only', message: 'Only the person who started this trip can do that.' }
    case 'trip_full':
      return { label: 'Trip is full', message: 'This trip is full. Ask your friend to make room.' }
    case 'sign_in_required':
      return { label: 'Sign in', message: 'Sign in to start a group trip.' }
    case 'token_expired':
      return { label: 'Sign in again', message: 'Your sign-in has run out. Sign in again, then try once more.' }
    case 'sign_in_unavailable':
      return { label: 'Unavailable', message: 'That way of signing in is not set up yet.' }
    case 'identity_rejected':
      return { label: 'Sign-in failed', message: 'That sign-in could not be verified. Try again.' }

    default: {
      // The API's own message beats a shrug — but only for the errors it writes *for people*.
      // A 5xx can carry internals (a driver's SQLSTATE, a stack frame), and those are never
      // shown, whatever the server said. Swallowing everything is how "Please try again."
      // came to stand for an expired link and a full trip alike; passing everything through
      // is how a database error ends up on someone's screen.
      const speaksToPeople = err.status > 0 && err.status < 500
      const message = speaksToPeople ? err.message?.trim() : ''
      if (message) return { label: 'Something went wrong', message }

      // A 5xx is ours, not theirs, and saying so is more use than "try again" — which for a
      // long time was all anyone was told, whatever had actually happened.
      return err.status >= 500
        ? { label: 'Odyssey is having trouble', message: 'Something went wrong on our side. Try again in a moment.' }
        : { label: 'Something went wrong', message: 'Please try again.' }
    }
  }
}

/**
 * Whether doing exactly the same thing again can work: no connection, too many requests, or a
 * server that is having trouble. Everything else needs something to change first.
 */
export function canRetry(err: unknown): boolean {
  if (!(err instanceof ApiError)) return false
  // A 503, but not a passing one: this deployment has no such sign-in.
  if (err.code === 'sign_in_unavailable') return false
  return err.status === 0 || err.status === 429 || err.status >= 500
}

export interface DownloadedFile {
  blob: Blob
  filename: string | null
}

/** `attachment; filename="a.pdf"` / `filename*=UTF-8''a%20b.pdf` → the bare, path-free file name. */
export function filenameFromDisposition(header: string | null | undefined): string | null {
  if (!header) return null
  const extended = /filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)/.exec(header)?.[1]
  let name: string | undefined
  if (extended) {
    try {
      name = decodeURIComponent(extended.trim())
    } catch {
      name = undefined
    }
  }
  name ??= /filename\s*=\s*"([^"]*)"/.exec(header)?.[1] ?? /filename\s*=\s*([^;]+)/.exec(header)?.[1]
  // Never trust a server-supplied path.
  const clean = name?.trim().split(/[\\/]/).pop()?.replace(/[\u0000-\u001f<>:"|?*]/g, '')
  return clean ? clean : null
}

/**
 * Where the sign-in token is kept between visits. Anonymous sessions stay in memory — there is
 * nothing worth persisting about them — but being signed out on every reload would make an
 * account pointless, so that one token is written down.
 */
export interface TokenStore {
  read(): string | null
  write(token: string | null): void
}

/** localStorage, but it throws in a private window and returns null with site data cleared. */
export function browserTokenStore(key = 'odyssey.auth'): TokenStore {
  return {
    read() {
      try {
        return globalThis.localStorage?.getItem(key) ?? null
      } catch {
        return null
      }
    },
    write(token) {
      try {
        if (token === null) globalThis.localStorage?.removeItem(key)
        else globalThis.localStorage?.setItem(key, token)
      } catch {
        // A viewer with storage blocked simply signs in again next time.
      }
    },
  }
}

/** How long an answer may take. A search and a plan ask a language model and Google first. */
const TIMEOUT_MS = 15_000
const SLOW_TIMEOUT_MS = 35_000
/** The first request of a visit can find the API asleep. */
const SESSION_TIMEOUT_MS = 30_000
/** So many trip passes the deletion of an account takes along. */
const MAX_TRIP_TOKENS = 50

interface RequestOptions {
  method?: string
  accept?: string
  headers?: Record<string, string>
  signal?: AbortSignal
  timeoutMs?: number
}

export interface ApiClientOptions {
  baseUrl: string
  fetch?: typeof fetch
  /** Refresh this long before the token's stated expiry. */
  expirySkewMs?: number
  now?: () => number
  store?: TokenStore
}

/**
 * Thin client for docs/api-contract.md. The anonymous session token lives in memory only —
 * never in storage — and is re-issued transparently when it expires.
 */
export class ApiClient {
  private readonly baseUrl: string
  private readonly fetchImpl: typeof fetch
  private readonly skew: number
  private readonly now: () => number
  private token: string | null = null
  private tokenExpiresAt = 0
  private pendingSession: Promise<string> | null = null
  private readonly store: TokenStore
  /** Set while signed in; used in place of the anonymous session token. */
  private readonly signedInWith = shallowRef<string | null>(null)
  private providers: ('apple' | 'google')[] = []
  /** Whether a session response has been read yet: only that says which providers exist. */
  private providersKnown = false

  constructor(options: ApiClientOptions) {
    this.baseUrl = options.baseUrl.replace(/\/+$/, '')
    this.fetchImpl = options.fetch ?? ((...args) => globalThis.fetch(...args))
    this.skew = options.expirySkewMs ?? 30_000
    this.now = options.now ?? (() => Date.now())
    this.store = options.store ?? browserTokenStore()
    this.accountToken = this.store.read()
  }

  /** Any request can find that the sign-in has run out, and what is on screen has to hear of it. */
  private get accountToken(): string | null {
    return this.signedInWith.value
  }

  private set accountToken(token: string | null) {
    this.signedInWith.value = token
  }

  get isSignedIn(): boolean {
    return this.accountToken !== null
  }

  /**
   * Which sign-in providers this deployment can actually use, learned from the session
   * response. Empty until the first session, which is the honest answer: better to show no
   * buttons for a moment than one that can only fail.
   */
  get signInProviders(): ('apple' | 'google')[] {
    return this.providers
  }

  /**
   * The same list, asked for when no session response has been read yet. A visit that starts
   * signed in sends its account token with every call and never asks for a session, so the list
   * would still be empty at the one moment it is needed: right after signing out, when the page
   * would then say that signing in is not set up.
   */
  async loadSignInProviders(): Promise<('apple' | 'google')[]> {
    if (!this.providersKnown) await this.requestSession()
    return this.providers
  }

  // ---- accounts ----------------------------------------------------------------

  async signIn(provider: 'apple' | 'google', idToken: string, name?: string): Promise<SignInResponse> {
    // Deliberately not through withSession: this call is what mints the account token, and a
    // 401 here means the identity was rejected, not that a session needs refreshing.
    const session = await this.send<SignInResponse>(
      '/v1/auth/sign-in',
      { provider, idToken, ...(name ? { name } : {}) },
      await this.ensureToken(),
    )
    this.accountToken = session.token
    this.store.write(session.token)
    return session
  }

  signOut(): void {
    this.accountToken = null
    this.store.write(null)
  }

  me(): Promise<Pick<SignInResponse, 'account' | 'confirmsWithApple'>> {
    return this.call('/v1/me', undefined, { method: 'GET' })
  }

  /**
   * Erasure: the account, its trips, and the person themselves in every trip these passes are for.
   *
   * Asked once and with the sign-in only, unlike `withSession`: an anonymous session would be told
   * `sign_in_required` as well, and that is also what a deletion is told whose first answer got lost.
   *
   * False = Odyssey may still be in the person's list of apps at Apple.
   */
  async deleteAccount(passes: string[], apple?: AppleConfirmation): Promise<boolean> {
    const token = this.accountToken
    if (token === null) throw new ApiError({ code: 'token_expired', status: 401, message: 'Nobody is signed in.' })
    try {
      const { signInEnded } = await this.send<{ signInEnded?: boolean }>('/v1/me', { tripTokens: passes.slice(0, MAX_TRIP_TOKENS), ...(apple ? { apple } : {}) }, token, { method: 'DELETE' })
      this.signOut()
      return signInEnded !== false
    } catch (err) {
      // The sign-in has run out. The account is still there, and signing in again is the way to it.
      if (err instanceof ApiError && err.isAuth && err.code !== 'sign_in_required') this.signOut()
      throw err
    }
  }

  // ---- group trips -------------------------------------------------------------

  /** `timeZone` is the clock `lastDay` is on. */
  createTrip(name: string, lastDay: string, timeZone: string): Promise<TripResponse> {
    return this.call('/v1/trips', { name, lastDay, timeZone })
  }

  /** The host only. `timeZone` counts for a trip that has none of its own. */
  changeLastDay(code: string, pass: string, lastDay: string, timeZone: string): Promise<TripAnswer> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}`, { lastDay, timeZone }, pass, 'PATCH')
  }

  myTrips(): Promise<{ trips: Trip[] }> {
    return this.call('/v1/trips', undefined, { method: 'GET' })
  }

  joinTrip(code: string, displayName: string): Promise<TripResponse> {
    return this.call(`/v1/trips/${encodeURIComponent(code)}/join`, { displayName })
  }

  /**
   * Whether an invite still leads anywhere, asked before anybody types a name for it. The answer
   * is yes or no: not what the trip is called, whose it is, or how many are in it.
   */
  async tripIsOpen(code: string): Promise<boolean> {
    try {
      await this.call(`/v1/trips/${encodeURIComponent(code)}/open`, undefined, { method: 'GET' })
      return true
    } catch (err) {
      if (err instanceof ApiError && (err.code === 'trip_not_found' || err.code === 'trip_ended')) return false
      throw err
    }
  }

  trip(code: string, pass: string): Promise<TripAnswer> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}`, undefined, pass, 'GET')
  }

  putPosition(code: string, pass: string, position: { lat: number, lng: number, accuracyM?: number }): Promise<TripAnswer> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}/me/position`, position, pass, 'PUT')
  }

  stopSharing(code: string, pass: string): Promise<TripAnswer> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}/me/position`, undefined, pass, 'DELETE')
  }

  leaveTrip(code: string, pass: string): Promise<{ left: boolean }> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}/me`, undefined, pass, 'DELETE')
  }

  endTrip(code: string, pass: string): Promise<{ ended: boolean }> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}`, undefined, pass, 'DELETE')
  }

  /** Puts the day plan on the trip, where everyone in it sees the same one. */
  sharePlan(code: string, pass: string, title: string, plan: TripPlan): Promise<TripAnswer> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}/plan`, { title, plan }, pass, 'PUT')
  }

  /**
   * Your own way to where the group is going. The server picks the stop from the plan's
   * timetable unless one is named, so three clients cannot disagree about where the group is.
   */
  memberRoute(code: string, pass: string, body: {
    origin: { lat: number, lng: number }
    mode: 'walk' | 'drive'
    localTime: string
    stopIndex?: number
  }): Promise<MemberRoute> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}/me/route`, body, pass, 'POST')
  }

  unsharePlan(code: string, pass: string): Promise<TripAnswer> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}/plan`, undefined, pass, 'DELETE')
  }

  /** To the person who started the trip. `memberId` null = the day on it. */
  report(code: string, pass: string, memberId: string | null, reason: ReportReason): Promise<TripAnswer> {
    return this.withPass(reportsOf(code, memberId), { reason }, pass)
  }

  /** The host has looked at it, and everything is fine. */
  dismissReports(code: string, pass: string, memberId: string | null): Promise<TripAnswer> {
    return this.withPass(reportsOf(code, memberId), undefined, pass, 'DELETE')
  }

  setBlocked(code: string, pass: string, memberId: string, blocked: boolean): Promise<TripAnswer> {
    return this.withPass(`${memberOf(code, memberId)}/block`, undefined, pass, blocked ? 'PUT' : 'DELETE')
  }

  /** The host only. It closes the invite as well. */
  removeMember(code: string, pass: string, memberId: string): Promise<TripAnswer> {
    return this.withPass(memberOf(code, memberId), undefined, pass, 'DELETE')
  }

  /** The host only. */
  openInvite(code: string, pass: string): Promise<TripAnswer> {
    return this.withPass(`/v1/trips/${encodeURIComponent(code)}`, { inviteOpen: true }, pass, 'PATCH')
  }

  // ---- plans sent as a link ------------------------------------------------------

  /** Opens /p/{id}. An expired link and a wrong one both come back as `shared_plan_not_found`. */
  planLink(id: string): Promise<{ sharedPlan: PlanLink }> {
    return this.call(`/v1/plans/shared/${encodeURIComponent(id)}`, undefined, { method: 'GET' })
  }

  /** Makes /p/{id}: the stops and their times, for 30 days, for anyone who has the link. */
  sharePlanLink(title: string, plan: TripPlan): Promise<{ sharedPlan: CreatedPlanLink }> {
    return this.call('/v1/plans/shared', { title, plan })
  }

  // ---- planning ----------------------------------------------------------------
  // What a person can stop, or can make out of date by asking for something else, takes a signal.

  /**
   * Gets the session before anybody needs it. It is also what wakes the API, which can take
   * seconds, while the person is still typing.
   */
  async warmUp(): Promise<void> {
    await this.ensureToken().catch(() => {})
  }

  searchLocations(query: string, signal?: AbortSignal): Promise<LocationSearchResponse> {
    return this.call('/v1/locations/search', { query }, { signal })
  }

  reverseLocation(coords: Coordinates, signal?: AbortSignal): Promise<ReverseLocationResponse> {
    return this.call('/v1/locations/reverse', { lat: coords.lat, lng: coords.lng }, { signal })
  }

  context(location: Coordinates, localTime: string, signal?: AbortSignal): Promise<ContextResponse> {
    return this.call('/v1/context', { location: { lat: location.lat, lng: location.lng }, localTime }, { signal })
  }

  searchVenues(request: VenueSearchRequest, signal?: AbortSignal): Promise<VenueSearchResponse> {
    return this.call('/v1/venues/search', request, { signal, timeoutMs: SLOW_TIMEOUT_MS })
  }

  travelTimes(request: TravelTimesRequest, signal?: AbortSignal): Promise<TravelTimesResponse> {
    return this.call('/v1/travel-times', request, { signal })
  }

  planDay(request: PlanRequest, signal?: AbortSignal): Promise<PlanResponse> {
    return this.call('/v1/plans', request, { signal, timeoutMs: SLOW_TIMEOUT_MS })
  }

  /** The PDF export: a binary body, through the same session / 401-retry path as everything else. */
  planPdf(request: PlanPdfRequest): Promise<DownloadedFile> {
    return this.withSession((token) => this.request('/v1/plans/pdf', request, token, { accept: 'application/pdf', timeoutMs: SLOW_TIMEOUT_MS },
      async (response) => ({ blob: await response.blob(), filename: filenameFromDisposition(response.headers.get('Content-Disposition')) })))
  }

  private async withSession<T>(call: (token: string) => Promise<T>): Promise<T> {
    try {
      return await call(await this.ensureToken())
    } catch (err) {
      if (!(err instanceof ApiError) || !err.isAuth || !this.sessionIsDead(err)) throw err
      // A dead account token cannot be refreshed — the person has to sign in again — so drop it
      // and fall back to an anonymous session rather than retrying it forever.
      if (this.accountToken) this.signOut()
      // token_expired / unauthenticated → one fresh session, one retry.
      this.token = null
      return call(await this.ensureToken())
    }
  }

  /**
   * 401 is also the answer to a trip pass that is no longer good, and to a guest asking for
   * something that needs an account. Neither says anything about the token that was sent: taking
   * them for a dead session signed people out because of an old trip.
   */
  private sessionIsDead(err: ApiError): boolean {
    if (err.code === 'not_a_member') return false
    return err.code !== 'sign_in_required' || this.accountToken !== null
  }

  private ensureToken(): Promise<string> {
    // Signed in: that token stands in for the session and lasts 30 days.
    if (this.accountToken) return Promise.resolve(this.accountToken)
    if (this.token && this.now() < this.tokenExpiresAt - this.skew) return Promise.resolve(this.token)
    return this.requestSession()
  }

  /** Asks for an anonymous session and keeps it. Single-flight: concurrent calls share one request. */
  private requestSession(): Promise<string> {
    this.pendingSession ??= this.send<SessionResponse>('/v1/session', { client: 'web' }, null, { timeoutMs: SESSION_TIMEOUT_MS })
      .then((session) => {
        this.token = session.token
        this.providers = Array.isArray(session.signInProviders) ? session.signInProviders : []
        this.providersKnown = true
        const expires = Date.parse(session.expiresAt)
        this.tokenExpiresAt = Number.isNaN(expires) ? this.now() + 5 * 60_000 : expires
        return session.token
      })
      .finally(() => {
        this.pendingSession = null
      })
    return this.pendingSession
  }

  private send<T>(path: string, body: unknown, token: string | null, options: RequestOptions = {}): Promise<T> {
    return this.request(path, body, token, options, (response) => response.json().catch(() => null) as Promise<T>)
  }

  private call<T>(path: string, body: unknown, options: RequestOptions = {}): Promise<T> {
    return this.withSession((token) => this.send<T>(path, body, token, options))
  }

  /** Requests inside a group trip carry the trip pass alongside the session token. */
  private withPass<T>(path: string, body: unknown, pass: string, method = 'POST'): Promise<T> {
    return this.call<T>(path, body, { method, headers: { 'X-Trip-Token': pass } })
  }

  /** Hands an OK response to `read`; every failure becomes an ApiError (errors are always JSON). */
  private async request<T>(path: string, body: unknown, token: string | null, options: RequestOptions, read: (response: Response) => Promise<T>): Promise<T> {
    const { method = 'POST', accept = 'application/json', headers = {}, signal, timeoutMs = TIMEOUT_MS } = options
    // Two things can end it early: whoever asked no longer wants to know, or it takes too long.
    const controller = new AbortController()
    let timedOut = false
    const timer = setTimeout(() => {
      timedOut = true
      controller.abort()
    }, timeoutMs)
    const stop = () => controller.abort()
    if (signal?.aborted) stop()
    signal?.addEventListener('abort', stop)

    try {
      const response = await this.fetchImpl(`${this.baseUrl}${path}`, {
        method,
        headers: {
          'Content-Type': 'application/json',
          Accept: accept === 'application/json' ? accept : `${accept}, application/json`,
          ...(token ? { Authorization: `Bearer ${token}` } : {}),
          ...headers,
        },
        // GET must not carry one; anything with coordinates is a POST or PUT by contract.
        ...(method === 'GET' || body === undefined ? {} : { body: JSON.stringify(body) }),
        credentials: 'omit',
        cache: 'no-store',
        signal: controller.signal,
      })
      if (!response.ok) throw await readError(response)
      const value = await read(response)
      // Cut off in the middle of the answer: a half-read one looks like an empty one.
      controller.signal.throwIfAborted()
      return value
    } catch (err) {
      if (err instanceof ApiError) throw err
      if (signal?.aborted) throw new ApiError({ code: 'aborted', status: 0, message: 'No longer needed.' })
      if (timedOut) throw new ApiError({ code: 'timeout', status: 0, message: 'The request took too long.' })
      throw new ApiError({ code: 'network_error', status: 0, message: 'Network request failed.' })
    } finally {
      clearTimeout(timer)
      signal?.removeEventListener('abort', stop)
    }
  }
}

async function readError(response: Response): Promise<ApiError> {
  const payload: unknown = await response.json().catch(() => null)
  const envelope = (payload as Partial<ApiErrorEnvelope> | null)?.error
  const retryAfter = Number(response.headers.get('Retry-After'))
  return new ApiError({
    code: typeof envelope?.code === 'string' ? envelope.code : 'server_error',
    status: response.status,
    message: typeof envelope?.message === 'string' ? envelope.message : 'Request failed.',
    details: envelope?.details,
    retryAfter: Number.isFinite(retryAfter) && retryAfter > 0 ? retryAfter : undefined,
  })
}
