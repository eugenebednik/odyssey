<?php

namespace App\Http\Middleware;

use Closure;
use Illuminate\Http\Request;
use Symfony\Component\HttpFoundation\Response;

class SecurityHeaders
{
    public function handle(Request $request, Closure $next): Response
    {
        return self::apply($next($request), $request->isSecure());
    }

    /** Also used by the exception renderer, which bypasses route middleware. */
    public static function apply(Response $response, bool $secure = false): Response
    {
        // Anything carrying a location must never be stored. Public, location-free
        // content (the legal notice) may opt out by setting its own "public" policy.
        // Symfony reorders the directives, so match the token rather than a prefix.
        $public = (bool) preg_match('/\bpublic\b/', (string) $response->headers->get('Cache-Control'));

        $headers = array_filter([
            'Cache-Control' => $public ? null : 'no-store',
            'X-Content-Type-Options' => 'nosniff',
            'X-Frame-Options' => 'DENY',
            'Referrer-Policy' => 'no-referrer',
            'Content-Security-Policy' => "default-src 'none'; frame-ancestors 'none'",
            'Cross-Origin-Resource-Policy' => 'same-site',
            'Permissions-Policy' => 'geolocation=(), camera=(), microphone=()',
        ]);

        if ($secure) {
            $headers['Strict-Transport-Security'] = 'max-age=63072000; includeSubDomains';
        }

        foreach ($headers as $name => $value) {
            $response->headers->set($name, $value);
        }
        $response->headers->remove('X-Powered-By');

        return $response;
    }
}
