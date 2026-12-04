<?php

namespace App\Octane;

use App\Integrations\Http\OutboundConnections;
use Illuminate\Database\DatabaseManager;
use Laravel\Octane\Events\RequestReceived;
use Laravel\Octane\Events\RequestTerminated;

/**
 * Keeps a worker's connections for as long as it is busy, and no longer.
 *
 * Between requests an Octane worker keeps its database connection and its HTTPS connections to
 * Google and the model provider, which is where the time goes that php-fpm spent reconnecting
 * on every request. A worker that has been idle for a while closes them before its next
 * request, because the machine may have been suspended in between and the other end has let
 * go of them (config/octane.php registers this for both events).
 */
final class CloseIdleConnections
{
    public function handle(RequestReceived|RequestTerminated $event): void
    {
        // The platform asks /healthz every few seconds. It uses no connection, and it must not
        // make a worker that nobody has called look busy.
        if ($event->request->is('healthz')) {
            return;
        }

        $connections = $event->sandbox->make(OutboundConnections::class);

        if ($event instanceof RequestTerminated) {
            $connections->touch();

            return;
        }

        if (! $connections->wokeUpStale()) {
            return;
        }

        /** @var DatabaseManager $database */
        $database = $event->sandbox->make('db');

        foreach ($database->getConnections() as $connection) {
            $connection->disconnect();
        }
    }
}
