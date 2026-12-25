<?php

arch()->preset()->php();
arch()->preset()->security();

arch('no debugging leftovers')
    ->expect(['dd', 'dump', 'ray', 'var_dump', 'print_r', 'env'])
    ->not->toBeUsedIn('App');

arch('contracts are interfaces')
    ->expect('App\Contracts')
    ->toBeInterfaces();

arch('the domain is framework-free and knows nothing about HTTP or vendors')
    ->expect('App\Domain')
    ->toUseNothing()
    ->ignoring(['App\Domain', 'InvalidArgumentException']);

arch('controllers stay thin: no direct vendor or provider access')
    ->expect('App\Http\Controllers')
    ->not->toUse(['App\Integrations', 'App\Contracts', 'Illuminate\Support\Facades\Http']);

/*
 * Odyssey held no user data at all until group trips arrived. It now stores four things: accounts,
 * trips with their last day and the day they share, the latest position of each trip member for as long
 * as it is shown, and plans someone shared as a link (for 30 days, without where they started). Plans kept
 * in an account before December 2026 may still be there; there are no new ones.
 * The rules below are what stops that list growing by accident.
 */

// Reaching the database from a new place should take a deliberate edit to this list, not a
// stray `use` statement. Everything that may touch it is named here.
arch('the database is reachable only from the models and the services that own them')
    ->expect(['Illuminate\Support\Facades\DB', 'Illuminate\Database\Eloquent\Model'])
    ->toOnlyBeUsedIn([
        'App\Models',
        'App\Services\AccountService',
        'App\Services\TripService',
        'App\Services\TripModerationService',
        'App\Services\SavedPlanService',
        'App\Services\SharedPlanService',
        'App\Console\Commands\PruneTrips',
        'App\Console\Commands\WatchTrips',
    ]);

// Planning without signing in is still anonymous, and that is the part people get for free.
// Nothing on the search or plan path may read or write a stored person.
arch('anonymous planning never touches stored data')
    ->expect(['App\Services\VenueSearchService', 'App\Services\DayPlanService', 'App\Domain'])
    ->not->toUse('App\Models');

// Sessions remain stateless signed tokens. No cookies, no server-side session store.
arch('no cookies and no server-side session')
    ->expect('App')
    ->not->toUse(['Illuminate\Support\Facades\Session', 'Illuminate\Support\Facades\Cookie']);

arch('only integrations talk to the outside world')
    ->expect('Illuminate\Http\Client')
    ->toOnlyBeUsedIn(['App\Integrations', 'App\Providers']);
