<?php

namespace App\Http\Middleware;

use App\Domain\TripCode;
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
 *
 * It is also the only reason a member can be told that their trip was *ended* rather than
 * watching the map quietly empty: see gone() below.
 */
class ResolveTripMember
{
    public function __construct(
        private readonly TripService $trips,
        private readonly TokenService $tokens,
    ) {}

    public function handle(Request $request, Closure $next): Response
    {
        $code = (string) $request->route('code');
        $trip = $this->trips->findByCode($code);
        $pass = (string) $request->header('X-Trip-Token', '');

        if ($pass === '') {
            if ($trip === null) {
                throw new ApiException(404, 'trip_not_found', 'That trip link is not valid any more.');
            }

            throw new ApiException(401, 'not_a_member', 'Join this trip to see it.');
        }

        try {
            $claims = $this->tokens->verify($pass, TokenService::TYPE_TRIP);
        } catch (Throwable) {
            if ($trip === null) {
                throw new ApiException(404, 'trip_not_found', 'That trip link is not valid any more.');
            }

            throw new ApiException(401, 'not_a_member', 'That trip pass is not valid any more.');
        }

        if ($trip === null) {
            throw $this->gone($code, $claims);
        }

        // A pass names the trip it was minted for, so one cannot be carried to another.
        if (($claims['tid'] ?? null) !== $trip->id) {
            throw new ApiException(401, 'not_a_member', 'That trip pass is for a different trip.');
        }

        $request->attributes->set('trip', $trip);
        $request->attributes->set('member', $this->trips->member($trip, (string) ($claims['sub'] ?? '')));

        return $next($request);
    }

    /**
     * There is no trip at this code. Whether that is worth explaining depends on who is asking.
     *
     * A pass names the trip it was minted for and expires with it, so a pass that still verifies
     * while its trip is missing means the trip went before its time — in practice, the host ended
     * it. Saying so needs nothing kept behind: the rows are genuinely deleted, and this is read
     * from the token the caller handed us.
     *
     * The message says the trip has ended, not who ended it. Only the host can end one, but
     * nothing here *witnessed* that, and a sentence that names someone should be sure.
     *
     * Anyone else, including someone holding a pass for a different trip, gets the same answer as
     * for a code that was never real. The distinction has to live here rather than in the
     * message, or it would become a way to test codes.
     *
     * @param  array<string, mixed>  $claims
     */
    private function gone(string $code, array $claims): ApiException
    {
        $mintedFor = $claims['cod'] ?? null;

        if (is_string($mintedFor) && TripCode::normalise($mintedFor) === TripCode::normalise($code)) {
            return new ApiException(410, 'trip_ended', 'This trip has ended.');
        }

        return new ApiException(404, 'trip_not_found', 'That trip link is not valid any more.');
    }
}
