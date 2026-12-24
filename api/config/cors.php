<?php

return [

    /*
    | Browsers may only call the API from the listed origins. Native apps are not
    | subject to CORS. No cookies are used, so credentials stay disabled.
    */

    'paths' => ['v1/*', 'healthz'],

    // Group trips added PUT (send my position), PATCH (the last day) and DELETE (stop sharing, leave, end a trip).
    'allowed_methods' => ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'OPTIONS'],

    'allowed_origins' => array_values(array_filter(array_map(
        'trim', explode(',', (string) env('CORS_ALLOWED_ORIGINS', 'http://localhost:3000')),
    ))),

    'allowed_origins_patterns' => [],

    // X-Trip-Token is the trip pass. Without it here the browser's preflight fails and every
    // trip request looks like a network outage to the client — native apps never see this.
    'allowed_headers' => ['Content-Type', 'Accept', 'Authorization', 'X-Trip-Token'],

    // Content-Disposition lets the web app read the PDF export's filename.
    'exposed_headers' => ['Retry-After', 'X-RateLimit-Limit', 'X-RateLimit-Remaining', 'Content-Disposition'],

    'max_age' => (int) env('CORS_MAX_AGE', 600),

    'supports_credentials' => false,

];
