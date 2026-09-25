<?php

use App\Domain\TripCode;
use App\Models\SavedPlan;
use App\Models\Trip;
use App\Models\TripMember;
use App\Models\User;
use Illuminate\Foundation\Testing\RefreshDatabase;

uses(RefreshDatabase::class);

function makeUser(array $attributes = []): User
{
    return User::create(array_replace([
        'provider' => 'apple',
        'provider_subject' => 'sub-'.uniqid(),
        'email' => 'someone@example.com',
        'display_name' => 'Roman',
    ], $attributes));
}

function makeTrip(?User $host = null, array $attributes = []): Trip
{
    return Trip::create(array_replace([
        'host_user_id' => ($host ?? makeUser())->id,
        'code' => TripCode::generate(),
        'name' => 'Lisbon weekend',
        'expires_at' => now()->addDays(30),
    ], $attributes));
}

it('stores an account with no password of any kind', function (): void {
    $user = makeUser();

    expect($user->id)->toBeString()
        ->and(array_keys($user->getAttributes()))->not->toContain('password')
        ->and(Schema::hasColumn('users', 'password'))->toBeFalse();
});

it('keeps only the latest position: a second ping replaces the first', function (): void {
    $member = TripMember::create([
        'trip_id' => makeTrip()->id,
        'display_name' => 'Eugene',
    ]);

    $member->putPosition(38.7118, -9.13, 12);
    $member->putPosition(38.7220, -9.14, 8);

    // One row, holding one position — there is nowhere for the earlier one to have gone.
    expect(TripMember::count())->toBe(1)
        ->and($member->fresh()->latitude)->toBe(38.722)
        ->and($member->fresh()->longitude)->toBe(-9.14)
        ->and($member->fresh()->accuracy_m)->toBe(8);
});

it('erases the coordinates when someone stops sharing', function (): void {
    $member = TripMember::create(['trip_id' => makeTrip()->id, 'display_name' => 'Eugene']);
    $member->putPosition(38.7118, -9.13, 12);

    $member->stopSharing();

    $fresh = $member->fresh();
    expect($fresh->sharing)->toBeFalse()
        ->and($fresh->latitude)->toBeNull()
        ->and($fresh->longitude)->toBeNull()
        ->and($fresh->position_at)->toBeNull()
        ->and($fresh->hasPosition())->toBeFalse();
});

it('takes every position with the trip when the trip goes', function (): void {
    $trip = makeTrip();
    TripMember::create(['trip_id' => $trip->id, 'display_name' => 'A'])->putPosition(1.0, 2.0, 5);
    TripMember::create(['trip_id' => $trip->id, 'display_name' => 'B'])->putPosition(3.0, 4.0, 5);

    $trip->delete();

    expect(TripMember::count())->toBe(0);
});

it('takes the trips and saved plans with the account when it is deleted', function (): void {
    $user = makeUser();
    $trip = makeTrip($user);
    TripMember::create(['trip_id' => $trip->id, 'user_id' => $user->id, 'display_name' => 'Host']);
    SavedPlan::create(['user_id' => $user->id, 'title' => 'Saturday', 'payload' => ['stops' => []]]);

    $user->delete();

    expect(Trip::count())->toBe(0)
        ->and(TripMember::count())->toBe(0)
        ->and(SavedPlan::count())->toBe(0);
});

it('generates share codes that are unguessable and free of look-alike characters', function (): void {
    $codes = collect(range(1, 200))->map(fn () => TripCode::generate());

    expect($codes->unique())->toHaveCount(200);
    $codes->each(function (string $code): void {
        expect(TripCode::looksValid($code))->toBeTrue()
            ->and($code)->not->toMatch('/[01ILOU]/');
    });
});

it('reads a code the way a person types it', function (): void {
    $code = TripCode::generate();

    expect(TripCode::normalise(strtolower($code)))->toBe($code)
        ->and(TripCode::normalise(' '.implode('-', str_split($code, 4)).' '))->toBe($code);
});
