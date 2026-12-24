<?php

namespace App\Http\Middleware;

use App\Exceptions\ApiException;
use Closure;
use Illuminate\Http\Request;
use Symfony\Component\HttpFoundation\Response;

/**
 * The API only speaks JSON: negotiate it regardless of the Accept header and
 * reject bodies that claim to be JSON but do not parse.
 */
class ForceJson
{
    public function handle(Request $request, Closure $next): Response
    {
        $request->headers->set('Accept', 'application/json');

        $body = $request->getContent();
        if ($body !== '' && in_array($request->method(), ['POST', 'DELETE'], true)) {
            if (! $request->isJson()) {
                throw new ApiException(415, 'unsupported_media_type', 'Send the body as application/json.');
            }

            json_decode($body);
            if (json_last_error() !== JSON_ERROR_NONE) {
                throw new ApiException(400, 'bad_request', 'The request body is not valid JSON.');
            }
        }

        return $next($request);
    }
}
