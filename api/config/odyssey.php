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
        'issuer' => env('ODYSSEY_SESSION_ISSUER', 'odyssey-api'),
        'audience' => env('ODYSSEY_SESSION_AUDIENCE', 'odyssey-client'),
    ],

    /*
    |--------------------------------------------------------------------------
    | Rate limits (requests per minute, per client IP)
    |--------------------------------------------------------------------------
    */
    'rate_limits' => [
        'global' => (int) env('ODYSSEY_RATE_LIMIT_GLOBAL', 120),
        'search' => (int) env('ODYSSEY_RATE_LIMIT_SEARCH', 12),
        'session' => (int) env('ODYSSEY_RATE_LIMIT_SESSION', 10),
    ],

    // Comma-separated proxy IPs/CIDRs whose X-Forwarded-* headers are trusted ("*" = all).
    'trusted_proxies' => env('TRUSTED_PROXIES', ''),

    'max_payload_bytes' => (int) env('ODYSSEY_MAX_PAYLOAD_BYTES', 16 * 1024),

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
        'provider' => env('LLM_PROVIDER', 'claude'),
        'max_output_tokens' => (int) env('LLM_MAX_OUTPUT_TOKENS', 8192),
    ],

    'anthropic' => [
        'key' => env('ANTHROPIC_API_KEY'),
        'model' => env('ANTHROPIC_MODEL', 'claude-sonnet-5'),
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
