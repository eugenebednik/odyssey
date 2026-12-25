<?php

return [

    /*
    |--------------------------------------------------------------------------
    | Anonymous sessions
    |--------------------------------------------------------------------------
    | Stateless signed tokens — nothing is persisted. When no secret is given
    | one is derived from APP_KEY, so rotating either invalidates all tokens.
    */
    'session' => [
        'secret' => env('ODYSSEY_SESSION_SECRET'),
        'ttl' => (int) env('ODYSSEY_SESSION_TTL', 3600),
        // A signed-in session lasts far longer: being bounced to a sign-in screen every hour
        // would be miserable, and the token carries no more authority than the account itself.
        'account_ttl' => (int) env('ODYSSEY_ACCOUNT_SESSION_TTL', 30 * 24 * 3600),
        'issuer' => env('ODYSSEY_SESSION_ISSUER', 'odyssey-api'),
        'audience' => env('ODYSSEY_SESSION_AUDIENCE', 'odyssey-client'),
    ],

    /*
    |--------------------------------------------------------------------------
    | Signing in
    |--------------------------------------------------------------------------
    | Apple and Google only. There is no password anywhere in Odyssey, so there
    | is no password for us to leak and no reset mail for us to send.
    |
    | The client ids are the audiences we accept in an identity token: a genuine
    | token minted for somebody else's app is still not ours to trust. Apple
    | needs the iOS bundle id and the web Services ID; Google needs each OAuth
    | client. Comma-separated. Empty means that provider is switched off.
    */
    'identity' => [
        'apple' => [
            'client_ids' => array_values(array_filter(array_map('trim', explode(',', (string) env('APPLE_CLIENT_IDS', ''))))),
            'issuers' => ['https://appleid.apple.com'],
            'jwks_url' => 'https://appleid.apple.com/auth/keys',
            // Only for ending somebody's Sign in with Apple when they delete their account. Empty = they
            // are told how to do it themselves. See docs/sign-in-setup.md.
            'team_id' => (string) env('APPLE_TEAM_ID', ''),
            'key_id' => (string) env('APPLE_KEY_ID', ''),
            'private_key' => (string) env('APPLE_PRIVATE_KEY', ''),
        ],
        'google' => [
            'client_ids' => array_values(array_filter(array_map('trim', explode(',', (string) env('GOOGLE_OAUTH_CLIENT_IDS', ''))))),
            'issuers' => ['https://accounts.google.com', 'accounts.google.com'],
            'jwks_url' => 'https://www.googleapis.com/oauth2/v3/certs',
        ],
    ],

    /*
    |--------------------------------------------------------------------------
    | Group trips
    |--------------------------------------------------------------------------
    | A trip is reachable by anyone holding its link, so it expires on its own:
    | trips:prune deletes anything past `lifetime_days` and the members cascade
    | with it. `web_url` is the origin a share link points at.
    |
    | A trip has a last day, at most `max_days_ahead` from today, so that no date
    | anybody sends keeps one alive for ever. `lifetime_days` counts from the end
    | of that day, or from the start of a trip that has none.
    |
    | `position_max_age` is how long a member's pin is still worth showing. A
    | phone that stopped pinging is a phone whose owner has closed the app or
    | lost signal, and a stale pin on a map is worse than no pin.
    */
    'trips' => [
        // Where this API is asked by the world. Only set where a machine that nobody asks is put to
        // sleep: trips:watch keeps it awake until the last position is erased.
        'own_address' => rtrim((string) env('ODYSSEY_OWN_ADDRESS', ''), '/'),
        'lifetime_days' => (int) env('ODYSSEY_TRIP_LIFETIME_DAYS', 30),
        'web_url' => rtrim((string) env('ODYSSEY_WEB_URL', 'http://localhost:3000'), '/'),
        'max_days_ahead' => (int) env('ODYSSEY_TRIP_MAX_DAYS_AHEAD', 365),
        'max_members' => (int) env('ODYSSEY_TRIP_MAX_MEMBERS', 25),
        'position_max_age_seconds' => (int) env('ODYSSEY_TRIP_POSITION_MAX_AGE', 300),
    ],

    /*
    |--------------------------------------------------------------------------
    | Rate limits (requests per minute)
    |--------------------------------------------------------------------------
    | Per client IP, with one deliberate exception. A group trip is a group of
    | people in the same place, which usually means one hotel wifi or one
    | tethered phone: the whole group arrives as a single IP. Limiting trip
    | traffic by IP would throttle exactly the groups the feature exists for —
    | at five seconds per position and five per refresh, six phones behind one
    | router exceed `global` — so those routes are limited per member instead,
    | and the per-IP number left behind is a wide abuse ceiling rather than a
    | pacing device.
    */
    'rate_limits' => [
        'global' => (int) env('ODYSSEY_RATE_LIMIT_GLOBAL', 120),
        'search' => (int) env('ODYSSEY_RATE_LIMIT_SEARCH', 12),
        // A day changed by hand (`keepOrder`): no model, at most one route, and several taps in a row.
        'plan_edit' => (int) env('ODYSSEY_RATE_LIMIT_PLAN_EDIT', 40),
        // Everyone who opens the link at once needs a session of their own, and issuing one
        // signs a token without reading or writing anything.
        'session' => (int) env('ODYSSEY_RATE_LIMIT_SESSION', 30),
        // Per member. One phone with a trip open sends a position and reads the map every five
        // seconds, so 24 a minute is ordinary use and this leaves room for reconnects.
        'trip_member' => (int) env('ODYSSEY_RATE_LIMIT_TRIP_MEMBER', 60),
        // Per IP, shared by every member behind it: a full `max_members` trip at ordinary use,
        // and then some.
        'trip_ip' => (int) env('ODYSSEY_RATE_LIMIT_TRIP_IP', 900),
        // The way to the group, per member and per address. Each one is a route from Google. The
        // clients ask again every 100 metres, which is 22 times a minute on a motorway.
        'trip_route_member' => (int) env('ODYSSEY_RATE_LIMIT_TRIP_ROUTE_MEMBER', 30),
        'trip_route_ip' => (int) env('ODYSSEY_RATE_LIMIT_TRIP_ROUTE_IP', 120),
    ],

    // Comma-separated proxy IPs/CIDRs whose X-Forwarded-* headers are trusted ("*" = all).
    'trusted_proxies' => env('TRUSTED_PROXIES', ''),

    'max_payload_bytes' => (int) env('ODYSSEY_MAX_PAYLOAD_BYTES', 32 * 1024),

    /*
    |--------------------------------------------------------------------------
    | Kept connections
    |--------------------------------------------------------------------------
    | Under Octane a worker keeps its database connection and its HTTPS connections to
    | Google and the model provider from one request to the next. A worker that has been
    | idle for longer than this many seconds closes them before its next request: the Fly
    | machine is suspended when nobody calls it, and a connection does not survive that.
    */
    'connections' => [
        'max_idle_seconds' => (float) env('ODYSSEY_CONNECTION_MAX_IDLE', 30),
    ],

    /*
    |--------------------------------------------------------------------------
    | Providers
    |--------------------------------------------------------------------------
    | auto = live when the relevant key is present, otherwise mock.
    | Production refuses to boot a mock provider.
    */
    'provider_mode' => env('ODYSSEY_PROVIDER_MODE', 'auto'), // auto | live | mock

    'google' => [
        // Server-side key: Places API (New), Geocoding API, Weather API.
        'maps_key' => env('GOOGLE_MAPS_API_KEY'),
        // Optional service account (JSON key contents, raw or base64 — or a file path).
        // Used for Places, Routes and Weather; Geocoding only accepts an API key.
        'service_account_json' => env('GOOGLE_SERVICE_ACCOUNT_JSON'),
        'service_account_file' => env('GOOGLE_SERVICE_ACCOUNT_FILE'),
        // auto = service account where possible, key elsewhere | api_key | service_account
        'auth' => env('GOOGLE_AUTH', 'auto'),
        'timeout' => (float) env('GOOGLE_HTTP_TIMEOUT', 8),
        'language' => env('GOOGLE_LANGUAGE', 'en'),
        'weather_enabled' => (bool) env('GOOGLE_WEATHER_ENABLED', true),
        // Routes API for real walking / driving times; off = straight-line estimates.
        'routes_enabled' => (bool) env('GOOGLE_ROUTES_ENABLED', true),
    ],

    /*
    | Which LLM plans and curates searches: claude | openai | gemini.
    | Both sit behind App\Contracts\LlmProvider and share prompts + schemas.
    */
    'llm' => [
        // The privacy text (LegalContent, "Who else sees it") names Anthropic: change it together with this.
        'provider' => env('LLM_PROVIDER', 'claude'),
        'max_output_tokens' => (int) env('LLM_MAX_OUTPUT_TOKENS', 8192),
    ],

    'anthropic' => [
        'key' => env('ANTHROPIC_API_KEY'),
        'model' => env('ANTHROPIC_MODEL', 'claude-sonnet-5-6'),
        // low | medium | high | xhigh | max — forwarded as output_config.effort ("" = API default)
        'effort' => env('ANTHROPIC_EFFORT', 'medium'),
        'timeout' => (float) env('ANTHROPIC_HTTP_TIMEOUT', 60),
        // Required only for organisation-level keys that are not scoped to a workspace.
        'workspace_id' => env('ANTHROPIC_WORKSPACE_ID'),
    ],

    'openai' => [
        'key' => env('OPENAI_API_KEY'),
        'model' => env('OPENAI_MODEL', 'gpt-5.5'),
        // none | minimal | low | medium | high — forwarded as reasoning.effort
        'reasoning_effort' => env('OPENAI_REASONING_EFFORT', 'medium'),
        'timeout' => (float) env('OPENAI_HTTP_TIMEOUT', 60),
        'base_url' => env('OPENAI_BASE_URL', 'https://api.openai.com/v1'),
    ],

    'gemini' => [
        'key' => env('GEMINI_API_KEY'),
        'model' => env('GEMINI_MODEL', 'gemini-3.8-flash'),
        'timeout' => (float) env('GEMINI_HTTP_TIMEOUT', 20),
        'temperature' => (float) env('GEMINI_TEMPERATURE', 0.4),
    ],

    /*
    |--------------------------------------------------------------------------
    | Search behaviour
    |--------------------------------------------------------------------------
    */
    'search' => [
        'default_limit' => (int) env('ODYSSEY_SEARCH_DEFAULT_LIMIT', 8),
        'max_searches' => (int) env('ODYSSEY_SEARCH_MAX_QUERIES', 4),
        'candidates_per_search' => (int) env('ODYSSEY_SEARCH_PAGE_SIZE', 20),
        // How many front-runners get their review excerpts sent to the LLM ("what to try").
        'review_candidates' => (int) env('ODYSSEY_SEARCH_REVIEW_CANDIDATES', 12),
        // Venues with at least this many ratings may show well-established common knowledge
        // ("Mona Lisa") that reviews do not happen to mention; it is labelled as such.
        'famous_rating_count' => (int) env('ODYSSEY_FAMOUS_RATING_COUNT', 3000),
        'max_candidates_for_llm' => (int) env('ODYSSEY_SEARCH_MAX_CANDIDATES', 30),
        'closing_soon_minutes' => (int) env('ODYSSEY_CLOSING_SOON_MINUTES', 90),
        'walk_meters_per_minute' => (float) env('ODYSSEY_WALK_SPEED_M_PER_MIN', 80),
        'min_radius_meters' => 100,
        // 100 miles (= 160.9 km): with driving in the mix the radar is no longer walk-sized.
        'max_radius_meters' => 161_000,
    ],

    /*
    |--------------------------------------------------------------------------
    | Response caching
    |--------------------------------------------------------------------------
    | Keys are hashes of the normalised request (rounded coordinates, bucketed
    | time) — never an IP, token or anything tied to a person. Opening status
    | and distances are recomputed on every request, so a cached search never
    | serves stale "open now" information.
    */
    'cache' => [
        'enabled' => (bool) env('ODYSSEY_CACHE_ENABLED', true),
        'store' => env('ODYSSEY_CACHE_STORE'), // null = default cache store
        'prefix' => env('ODYSSEY_CACHE_PREFIX', 'ody:v1:'),
        'ttl' => [
            'search' => (int) env('ODYSSEY_CACHE_TTL_SEARCH', 900),
            'geocode' => (int) env('ODYSSEY_CACHE_TTL_GEOCODE', 86_400),
            'context' => (int) env('ODYSSEY_CACHE_TTL_CONTEXT', 900),
            'travel' => (int) env('ODYSSEY_CACHE_TTL_TRAVEL', 900),
        ],
        // 3 decimals ≈ 110 m: GPS jitter still hits the cache.
        'coordinate_precision' => (int) env('ODYSSEY_CACHE_COORD_PRECISION', 3),
        // Requests inside the same N-minute slot share a cache entry.
        'time_bucket_minutes' => (int) env('ODYSSEY_CACHE_TIME_BUCKET', 15),
    ],

];
