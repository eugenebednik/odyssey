<?php

use App\Domain\TripCode;
use App\Models\Trip;
use App\Models\TripMember;
use App\Models\User;
use Illuminate\Testing\TestResponse;
use Tests\TestCase;

pest()->extend(TestCase::class)->in('Feature', 'Integration');

/** A valid bearer token header for authenticated endpoints. */
function bearer(): array
{
    $token = test()->postJson('/v1/session', ['client' => 'web'])->json('token');

    return ['Authorization' => "Bearer $token"];
}

/** Signs in with the mock identity verifier and returns headers for that account. */
function signedIn(string $subject = 'roman', string $name = 'Roman'): array
{
    $token = test()->postJson('/v1/auth/sign-in', [
        'provider' => 'apple',
        'idToken' => "mock:$subject:$subject@example.com:$name",
    ], bearer())->assertCreated()->json('token');

    return ['Authorization' => "Bearer $token"];
}

/** The host, their trip, and the pass that proves they are in it. */
function hostedTrip(string $name = 'Lisbon weekend'): array
{
    $host = signedIn();
    $created = test()->postJson('/v1/trips', ['name' => $name], $host)->assertCreated();

    return [$host, $created->json('trip'), $created->json('tripToken')];
}

/** A trip pass rides alongside a session token; it does not replace one. */
function pass(array $headers, string $tripToken): array
{
    return ($headers ?: bearer()) + ['X-Trip-Token' => $tripToken];
}

/** Joins a trip under that name and hands back the pass. */
function joinAs(string $name, string $code, array $headers): string
{
    return test()->postJson("/v1/trips/$code/join", ['displayName' => $name], $headers)->assertCreated()->json('tripToken');
}

/** A trip in the database that expires then, with one person on its map. */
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

/** A valid venue search body; override any part of it. */
function searchBody(array $overrides = []): array
{
    return array_replace_recursive([
        'location' => ['lat' => 38.7118, 'lng' => -9.13, 'label' => 'Alfama · Lisbon'],
        'localTime' => '2026-09-20T14:20', // a Sunday
        'radius' => ['value' => 2, 'unit' => 'km'],
        'query' => 'Show me museums',
    ], $overrides);
}

function search(array $overrides = []): TestResponse
{
    return test()->postJson('/v1/venues/search', searchBody($overrides), bearer());
}

/** Google-style weekly periods: the same hours every day. */
function daily(int $openHour, int $closeHour, int $openMinute = 0, int $closeMinute = 0): array
{
    return array_map(fn (int $day) => [
        'open' => ['day' => $day, 'hour' => $openHour, 'minute' => $openMinute],
        'close' => [
            'day' => $closeHour < $openHour ? ($day + 1) % 7 : $day,
            'hour' => $closeHour,
            'minute' => $closeMinute,
        ],
    ], range(0, 6));
}
