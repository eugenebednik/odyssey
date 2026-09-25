<?php

namespace App\Http\Middleware;

use App\Exceptions\ApiException;
use App\Services\TokenService;
use Closure;
use Firebase\JWT\ExpiredException;
use Illuminate\Http\Request;
use Symfony\Component\HttpFoundation\Response;
use Throwable;

class AuthenticateSession
{
    public function __construct(private readonly TokenService $tokens) {}

    public function handle(Request $request, Closure $next): Response
    {
        $token = $request->bearerToken();
        if ($token === null || $token === '') {
            throw new ApiException(401, 'unauthenticated', 'A session token is required.');
        }

        try {
            // Kept on the request so RequireAccount can read `uid` without verifying twice.
            $request->attributes->set('session', $this->tokens->verify($token));
        } catch (ExpiredException) {
            throw new ApiException(401, 'token_expired', 'The session token has expired.');
        } catch (Throwable) {
            throw new ApiException(401, 'unauthenticated', 'The session token is invalid.');
        }

        return $next($request);
    }
}
