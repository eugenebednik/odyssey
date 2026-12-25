<?php

use App\Models\TripMember;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Support\Facades\Http;
use Illuminate\Support\Sleep;

uses(RefreshDatabase::class);

beforeEach(function () {
    config(['odyssey.trips.own_address' => 'https://api.example']);
    Http::fake(['https://api.example/healthz' => Http::response(['status' => 'ok'])]);
    Sleep::fake(syncWithCarbon: true);
});

it('erases a position five minutes after the last one was sent, and stays awake until then', function () {
    trip(now()->addDays(30));

    test()->artisan('trips:watch', ['--rounds' => 14])->assertSuccessful();
    expect(TripMember::whereNotNull('latitude')->count())->toBe(1);
    Http::assertSentCount(14);

    test()->artisan('trips:watch', ['--rounds' => 4])->assertSuccessful();
    expect(TripMember::whereNotNull('latitude')->orWhereNotNull('position_at')->count())->toBe(0);

    // Nobody's position is there any more: the machine may sleep.
    $asked = count(Http::recorded());
    test()->artisan('trips:watch', ['--rounds' => 5])->assertSuccessful();
    Http::assertSentCount($asked);
});

it('erases the positions in a trip that is over, whoever is still sending', function () {
    $trip = trip(now()->addDays(30));
    $trip->forceFill(['ends_at' => now()->subSecond()])->save();

    test()->artisan('trips:watch', ['--rounds' => 1])->assertSuccessful();

    expect(TripMember::whereNotNull('latitude')->count())->toBe(0);
    Http::assertNothingSent();
});

it('looks once a minute while there is nothing to erase', function () {
    test()->artisan('trips:watch', ['--rounds' => 3])->assertSuccessful();
    Sleep::assertSequence([Sleep::for(60)->seconds(), Sleep::for(60)->seconds()]);
});

it('asks nobody where a machine is never put to sleep', function () {
    config(['odyssey.trips.own_address' => '']);
    trip(now()->addDays(30));

    test()->artisan('trips:watch', ['--rounds' => 2])->assertSuccessful();

    Http::assertNothingSent();
});

it('goes on when its own address or the database does not answer, but not for ever', function () {
    Http::fake(fn () => throw new RuntimeException('no line'));
    trip(now()->addDays(30));
    test()->artisan('trips:watch', ['--rounds' => 2])->assertSuccessful();

    $real = config('database.default');
    config(['database.default' => 'gone', 'database.connections.gone' => ['driver' => 'sqlite', 'database' => '/nowhere/at-all.sqlite']]);
    test()->artisan('trips:watch', ['--rounds' => 40])->assertSuccessful();
    config(['database.default' => $real]);

    // Twenty seconds apart while a position may be stored, and a minute once it has been waited long enough.
    Sleep::assertSlept(fn ($duration) => (int) $duration->totalSeconds === 60, 24);
});
