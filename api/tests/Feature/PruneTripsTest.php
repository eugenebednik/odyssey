<?php

use App\Domain\TripCode;
use App\Models\Trip;
use App\Models\TripMember;
use App\Models\User;
use Illuminate\Foundation\Testing\RefreshDatabase;

uses(RefreshDatabase::class);

function trip(string $expiresAt): Trip
{
    $host = User::create([
        'provider' => 'apple',
        'provider_subject' => 'sub-'.uniqid(),
        'display_name' => 'Roman',
    ]);

    $trip = Trip::create([
        'host_user_id' => $host->id,
        'code' => TripCode::generate(),
        'name' => 'Trip',
        'expires_at' => $expiresAt,
    ]);

    TripMember::create(['trip_id' => $trip->id, 'display_name' => 'Eugene'])
        ->putPosition(38.7118, -9.13, 10);

    return $trip;
}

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
