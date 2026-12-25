<?php

namespace App\Console\Commands;

use App\Integrations\Http\OwnAddress;
use App\Models\TripMember;
use Illuminate\Console\Command;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Log;
use Illuminate\Support\Sleep;
use Throwable;

/**
 * Runs beside the server for as long as it is awake (docker/entrypoint.sh) and erases, within a minute,
 * what nobody is shown any more.
 *
 * The machine sleeps when nobody asks it for anything, and asleep it erases nothing. So as long as anybody's
 * position is stored, this asks for the API's own health page, which keeps the machine awake. A position is
 * erased five minutes after the last one was sent, so that is not for long, and then it may sleep.
 */
class WatchTrips extends Command
{
    private const int EVERY_SECONDS = 60;

    /** The machine is looked at every few minutes, and only at whether somebody is asking right then. */
    private const int WHILE_POSITIONS_ARE_STORED = 20;

    /** Then it ends, and the entry point starts a new one: nothing it holds on to can grow for ever. */
    private const int ROUNDS = 1440;

    /** So long is a database that does not answer waited for. After that the machine may sleep, too. */
    private const int FAILURES = 15;

    private int $failures = 0;

    protected $signature = 'trips:watch {--rounds= : End after this many rounds}';

    protected $description = 'Erase old positions every minute, and stay awake until the last one is gone';

    public function handle(OwnAddress $self): int
    {
        $rounds = (int) ($this->option('rounds') ?? self::ROUNDS);

        for ($round = 1; $round <= $rounds; $round++) {
            $stored = $this->erase();
            if ($stored) {
                $self->stayAwake();
            }
            if ($round < $rounds) {
                Sleep::for($stored ? self::WHILE_POSITIONS_ARE_STORED : self::EVERY_SECONDS)->seconds();
            }
        }

        return self::SUCCESS;
    }

    /** Whether anybody's position is still there. A database that does not answer may well hold one. */
    private function erase(): bool
    {
        try {
            $this->callSilently(PruneTrips::class);
            $this->callSilently(PruneSharedPlans::class);

            $this->failures = 0;

            return TripMember::whereNotNull('latitude')->exists();
        } catch (Throwable $e) {
            // After a sleep the connection may be one the other side has closed. The next round opens a new one.
            DB::disconnect();
            Log::warning('Old positions could not be erased just now.', ['reason' => $e::class]);

            return ++$this->failures <= self::FAILURES;
        }
    }
}
