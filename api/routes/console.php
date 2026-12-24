<?php

use Illuminate\Foundation\Inspiring;
use Illuminate\Support\Facades\Artisan;
use Illuminate\Support\Facades\Schedule;

Artisan::command('inspire', function () {
    $this->comment(Inspiring::quote());
})->purpose('Display an inspiring quote');

// Nobody is shown on the map of a trip that is over, and an expired trip stops working by itself;
// this is what stops us still holding the positions a minute later.
Schedule::command('trips:prune')->everyMinute();
// Shared plan links last 30 days, and the same goes for them.
Schedule::command('plans:prune-shared')->hourly();
