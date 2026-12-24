<?php

namespace App\Http\Middleware;

use App\Console\Commands\PruneSharedPlans;
use App\Console\Commands\PruneTrips;
use Closure;
use Illuminate\Contracts\Cache\Repository as Cache;
use Illuminate\Http\Request;
use Illuminate\Support\Facades\Artisan;
use Symfony\Component\HttpFoundation\Response;
use Throwable;

/**
 * Erases the positions of trips that are over, and deletes expired trips and plan links past their
 * 30 days, while the app is awake.
 *
 * The API scales to zero, so there is no process sitting around for a scheduler to live in —
 * `schedule:work` would mean paying for a machine to stay up purely to run one command.
 * Instead the work happens on the back of a request that was going to wake the machine
 * anyway: after the response has been sent, at most once a minute, and never where a caller can
 * feel it.
 *
 * This matters more than it looks. A trip that is over shows nobody any more, and an expired one
 * stops *working* on its own — but the rows, including every member's last position, sit there
 * until something erases them. The privacy policy says they go. This is what makes that true, also
 * for a trip nobody asks for again.
 *
 * Shared plan links are the same promise: the privacy policy says one is deleted 30 days after
 * it is shared, so they go out on the same pass.
 *
 * It is not a guarantee on its own: an API nobody calls never prunes. `trips:prune` and
 * `plans:prune-shared` stay commands, and docs/deploy-fly.md describes the scheduled machine
 * for the deterministic belt.
 */
class PruneExpiredTrips
{
    /** A few queries that mostly find nothing, and no position is held for long after its trip. */
    private const EVERY_SECONDS = 60;

    private const KEY = 'odyssey.trips.pruned-at';

    public function __construct(private readonly Cache $cache) {}

    public function handle(Request $request, Closure $next): Response
    {
        return $next($request);
    }

    /** Runs after the response has gone out, so nobody waits for it. */
    public function terminate(Request $request, Response $response): void
    {
        try {
            // One machine does the work per interval. `add` is atomic, so two requests racing
            // each other cannot both start a prune.
            if (! $this->cache->add(self::KEY, true, self::EVERY_SECONDS)) {
                return;
            }

            Artisan::call(PruneTrips::class);
            Artisan::call(PruneSharedPlans::class);
        } catch (Throwable) {
            // Everything here is inside the guard, including reaching the cache: the response
            // has already gone out, so nothing that happens now may escape. An unreachable
            // cache is the likeliest failure and the one most likely to be missed — the catch
            // originally covered only the prune itself, and a test proved it.
        }
    }
}
