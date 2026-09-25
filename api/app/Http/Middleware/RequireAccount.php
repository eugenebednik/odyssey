<?php

namespace App\Http\Middleware;

use App\Exceptions\ApiException;
use App\Services\AccountService;
use Closure;
use Illuminate\Http\Request;
use Symfony\Component\HttpFoundation\Response;

/**
 * For the few things that need an account rather than a session: hosting a trip, and keeping a
 * plan. Everything else in Odyssey works without signing in and should stay that way.
 */
class RequireAccount
{
    public function __construct(private readonly AccountService $accounts) {}

    public function handle(Request $request, Closure $next): Response
    {
        $claims = (array) $request->attributes->get('session', []);
        $userId = $claims['uid'] ?? null;

        if (! is_string($userId) || $userId === '') {
            throw new ApiException(401, 'sign_in_required', 'Sign in to do that.');
        }

        // The account may have been deleted since the token was issued; the token outlives it.
        $user = $this->accounts->find($userId);
        if ($user === null) {
            throw new ApiException(401, 'sign_in_required', 'That account no longer exists.');
        }

        $request->attributes->set('account', $user);

        return $next($request);
    }
}
