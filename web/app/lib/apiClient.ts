import type {
  ApiErrorEnvelope,
  ContextResponse,
  Coordinates,
  LocationSearchResponse,
  ReverseLocationResponse,
  SessionResponse,
  TravelTimesRequest,
  TravelTimesResponse,
  VenueSearchRequest,
  VenueSearchResponse,
} from '~/types/api'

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
  if (!(err instanceof ApiError)) return { label: 'Something went wrong', message: 'Please try again.' }
  switch (err.code) {
    case 'network_error':
      return { label: 'Offline', message: "Can't reach Odyssey. Check your connection and try again." }
    case 'rate_limited':
      return {
        label: 'Slow down',
        message: err.retryAfter ? `Too many requests — try again in ${err.retryAfter}s.` : 'Too many requests — try again in a moment.',
      }
    case 'location_not_found':
      return { label: 'Not found', message: "I couldn't find that place. Try a city or neighbourhood." }
    case 'validation_failed': {
      const first = err.details ? Object.values(err.details)[0]?.[0] : undefined
      return { label: 'Check your request', message: first ?? err.message }
    }
    case 'upstream_failed':
      return { label: 'Service unavailable', message: 'Venue data is unavailable right now. Try again shortly.' }
    default:
      return { label: 'Something went wrong', message: 'Please try again.' }
  }
}

export interface ApiClientOptions {
  baseUrl: string
  fetch?: typeof fetch
  /** Refresh this long before the token's stated expiry. */
  expirySkewMs?: number
  now?: () => number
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

  constructor(options: ApiClientOptions) {
    this.baseUrl = options.baseUrl.replace(/\/+$/, '')
    this.fetchImpl = options.fetch ?? ((...args) => globalThis.fetch(...args))
    this.skew = options.expirySkewMs ?? 30_000
    this.now = options.now ?? (() => Date.now())
  }

  searchLocations(query: string): Promise<LocationSearchResponse> {
    return this.post('/v1/locations/search', { query })
  }

  reverseLocation(coords: Coordinates): Promise<ReverseLocationResponse> {
    return this.post('/v1/locations/reverse', { lat: coords.lat, lng: coords.lng })
  }

  context(location: Coordinates, localTime: string): Promise<ContextResponse> {
    return this.post('/v1/context', { location: { lat: location.lat, lng: location.lng }, localTime })
  }

  searchVenues(request: VenueSearchRequest): Promise<VenueSearchResponse> {
    return this.post('/v1/venues/search', request)
  }

  travelTimes(request: TravelTimesRequest): Promise<TravelTimesResponse> {
    return this.post('/v1/travel-times', request)
  }

  private async post<T>(path: string, body: unknown): Promise<T> {
    try {
      return await this.send<T>(path, body, await this.ensureToken())
    } catch (err) {
      if (!(err instanceof ApiError) || !err.isAuth) throw err
      // token_expired / unauthenticated → one fresh session, one retry.
      this.token = null
      return this.send<T>(path, body, await this.ensureToken())
    }
  }

  private ensureToken(): Promise<string> {
    if (this.token && this.now() < this.tokenExpiresAt - this.skew) return Promise.resolve(this.token)
    // Single-flight: concurrent calls share one session request.
    this.pendingSession ??= this.send<SessionResponse>('/v1/session', { client: 'web' }, null)
      .then((session) => {
        this.token = session.token
        const expires = Date.parse(session.expiresAt)
        this.tokenExpiresAt = Number.isNaN(expires) ? this.now() + 5 * 60_000 : expires
        return session.token
      })
      .finally(() => {
        this.pendingSession = null
      })
    return this.pendingSession
  }

  private async send<T>(path: string, body: unknown, token: string | null): Promise<T> {
    let response: Response
    try {
      response = await this.fetchImpl(`${this.baseUrl}${path}`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Accept: 'application/json',
          ...(token ? { Authorization: `Bearer ${token}` } : {}),
        },
        body: JSON.stringify(body),
        credentials: 'omit',
        cache: 'no-store',
      })
    } catch {
      throw new ApiError({ code: 'network_error', status: 0, message: 'Network request failed.' })
    }

    const payload: unknown = await response.json().catch(() => null)
    if (response.ok) return payload as T

    const envelope = (payload as Partial<ApiErrorEnvelope> | null)?.error
    const retryAfter = Number(response.headers.get('Retry-After'))
    throw new ApiError({
      code: typeof envelope?.code === 'string' ? envelope.code : 'server_error',
      status: response.status,
      message: typeof envelope?.message === 'string' ? envelope.message : 'Request failed.',
      details: envelope?.details,
      retryAfter: Number.isFinite(retryAfter) && retryAfter > 0 ? retryAfter : undefined,
    })
  }
}
