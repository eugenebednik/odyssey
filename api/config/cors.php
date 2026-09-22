<?php

return [

    /*
    | Browsers may only call the API from the listed origins. Native apps are not
    | subject to CORS. No cookies are used, so credentials stay disabled.
    */

    'paths' => ['v1/*', 'healthz'],

    'allowed_methods' => ['GET', 'POST', 'OPTIONS'],

    'allowed_origins' => array_values(array_filter(array_map(
        'trim', explode(',', (string) env('CORS_ALLOWED_ORIGINS', 'http://localhost:3000')),
    ))),

    'allowed_origins_patterns' => [],

    'allowed_headers' => ['Content-Type', 'Accept', 'Authorization'],

    // Content-Disposition lets the web app read the PDF export's filename.
    'exposed_headers' => ['Retry-After', 'X-RateLimit-Limit', 'X-RateLimit-Remaining', 'Content-Disposition'],

    'max_age' => (int) env('CORS_MAX_AGE', 600),

    'supports_credentials' => false,

];
