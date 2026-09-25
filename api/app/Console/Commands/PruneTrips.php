<?php

namespace App\Console\Commands;

use App\Models\Trip;
use Carbon\CarbonImmutable;
use Illuminate\Console\Command;

/**
 * Deletes trips that have run out their thirty days, and every member row with them.
 *
 * The API already refuses an expired trip, so this is not what keeps the link from working —
 * it is what stops us holding people's last known positions after we said we would not. Data
 * we no longer need is data we should not still have.
 */
class PruneTrips extends Command
{
    protected $signature = 'trips:prune';

    protected $description = 'Delete expired group trips and the positions inside them';

    public function handle(): int
    {
        // Deleted one at a time so the foreign key cascade runs for each; a mass delete on the
        // query builder would skip the model events and, on SQLite, the cascade with them.
        $expired = Trip::where('expires_at', '<=', CarbonImmutable::now())->get();

        $expired->each(fn (Trip $trip) => $trip->delete());

        $this->info("Pruned {$expired->count()} expired trip(s).");

        return self::SUCCESS;
    }
}
