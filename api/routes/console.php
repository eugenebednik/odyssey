<?php

use Illuminate\Foundation\Inspiring;
use Illuminate\Support\Facades\Artisan;
use Illuminate\Support\Facades\Schedule;

Artisan::command('inspire', function () {
    $this->comment(Inspiring::quote());
})->purpose('Display an inspiring quote');

// Expired trips stop working the moment they expire; this is what stops us still holding the
// positions inside them an hour later. Hourly rather than daily for the same reason.
Schedule::command('trips:prune')->hourly();
// Shared plan links last 30 days, and the same goes for them.
Schedule::command('plans:prune-shared')->hourly();
