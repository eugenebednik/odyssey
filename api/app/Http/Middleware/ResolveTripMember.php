<?php

namespace App\Http\Middleware;

use App\Exceptions\ApiException;
use App\Services\TokenService;
use App\Services\TripService;
use Closure;
use Illuminate\Http\Request;
use Symfony\Component\HttpFoundation\Response;
use Throwable;

/**
 * Establishes who the caller is inside a group trip, from the trip pass they were handed when
 * they joined.
 *
 * The pass is a separate token from the session, sent as X-Trip-Token. Keeping the two apart is
 * what stops a guest becoming a second pin every time they reload the page: their session is
 * anonymous and its subject is random and never stored, so the trip pass is the only durable
 * thing tying them to their row. It also lets one person hold passes for several trips at once,
 * and expires with the trip rather than with the session.
 */
class ResolveTripMember
{
    public function __construct(
        private readonly TripService $trips,
        private readonly TokenService $tokens,
    ) {}

    public function handle(Request $request, Closure $next): Response
    {
        $trip = $this->trips->byCode((string) $request->route('code'));
        $pass = (string) $request->header('X-Trip-Token', '');

        if ($pass === '') {
            throw new ApiException(401, 'not_a_member', 'Join this trip to see it.');
        }

        try {
            $claims = $this->tokens->verify($pass, TokenService::TYPE_TRIP);
        } catch (Throwable) {
            throw new ApiException(401, 'not_a_member', 'That trip pass is not valid any more.');
        }

        // A pass names the trip it was minted for, so one cannot be carried to another.
        if (($claims['tid'] ?? null) !== $trip->id) {
            throw new ApiException(401, 'not_a_member', 'That trip pass is for a different trip.');
        }

        $request->attributes->set('trip', $trip);
        $request->attributes->set('member', $this->trips->member($trip, (string) ($claims['sub'] ?? '')));

        return $next($request);
    }
}
