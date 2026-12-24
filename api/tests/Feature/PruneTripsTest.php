<?php

use App\Models\Trip;
use App\Models\TripMember;
use Illuminate\Foundation\Testing\RefreshDatabase;

uses(RefreshDatabase::class);

it('deletes expired trips and every position inside them', function () {
    $live = trip(now()->addDay());
    trip(now()->subMinute());

    $this->artisan('trips:prune')->assertSuccessful();

    expect(Trip::pluck('id')->all())->toBe([$live->id])
        // The expired trip's member went with it: we are not still holding where they were.
        ->and(TripMember::count())->toBe(1);
});

it('leaves a trip alone right up to the moment it expires', function () {
    trip(now()->addSeconds(30));

    $this->artisan('trips:prune')->assertSuccessful();

    expect(Trip::count())->toBe(1);
});
