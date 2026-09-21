<?php

namespace App\Http\Middleware;

use App\Exceptions\ApiException;
use Closure;
use Illuminate\Http\Request;
use Symfony\Component\HttpFoundation\Response;

class LimitPayloadSize
{
    public function handle(Request $request, Closure $next): Response
    {
        $max = (int) config('odyssey.max_payload_bytes');
        $declared = (int) $request->headers->get('Content-Length', '0');

        if ($declared > $max || strlen($request->getContent()) > $max) {
            throw new ApiException(413, 'payload_too_large', 'The request body is too large.');
        }

        return $next($request);
    }
}
