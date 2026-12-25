<?php

use App\Http\Middleware\PruneExpiredTrips;
use App\Models\SharedPlan;
use App\Models\Trip;
use App\Models\TripMember;
use Illuminate\Contracts\Cache\Repository;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Http\Response;
use Illuminate\Support\Facades\Cache;

uses(RefreshDatabase::class);

beforeEach(fn () => Cache::forget('odyssey.trips.pruned-at'));

it('deletes expired trips while answering an ordinary request', function () {
    $expired = trip(now()->subMinute());
    $live = trip(now()->addDay());

    // Anything at all — the work rides on a request that woke the machine anyway.
    test()->postJson('/v1/session', ['client' => 'web'])->assertCreated();

    expect(Trip::pluck('id')->all())->toBe([$live->id])
        // The expired trip's member went with it: we are not still holding where they were.
        ->and(TripMember::count())->toBe(1)
        ->and($expired->fresh())->toBeNull();
});

it('deletes plan links past their 30 days on the same pass', function () {
    SharedPlan::create(['id' => 'ABCDEFGHJK', 'title' => 'Old', 'payload' => ['stops' => []], 'expires_at' => now()->subMinute()]);
    SharedPlan::create(['id' => 'BCDEFGHJKM', 'title' => 'New', 'payload' => ['stops' => []], 'expires_at' => now()->addDay()]);

    test()->postJson('/v1/session', ['client' => 'web'])->assertCreated();

    expect(SharedPlan::pluck('id')->all())->toBe(['BCDEFGHJKM']);
});

it('does the work at most once a minute, however many requests arrive', function () {
    trip(now()->subMinute());
    test()->postJson('/v1/session', ['client' => 'web'])->assertCreated();
    expect(Trip::count())->toBe(0);

    // A trip that expires moments later survives until the next interval rather than being
    // pruned by every request that happens to arrive.
    trip(now()->subMinute());
    test()->postJson('/v1/session', ['client' => 'web'])->assertCreated();

    expect(Trip::count())->toBe(1);

    test()->travel(61)->seconds();
    test()->postJson('/v1/session', ['client' => 'web'])->assertCreated();
    expect(Trip::count())->toBe(0);
});

// The API sleeps when nobody uses Odyssey, so a workflow asks for this page every hour. Nothing else
// is needed for the clean-up to run: no token, no trip, no JSON header.
it('does all of it when the health page is asked for, as the hourly wake-up does', function () {
    trip(now()->subMinute());
    $over = trip(now()->addDays(30));
    $over->forceFill(['ends_at' => now()->subMinute()])->save();
    $running = trip(now()->addDays(30));
    TripMember::where('trip_id', $running->id)->update(['position_at' => now()->subMinutes(5)]);
    expect(TripMember::whereNotNull('latitude')->count())->toBe(3);

    test()->get('/healthz')->assertOk()->assertExactJson(['status' => 'ok']);

    expect(Trip::pluck('id')->sort()->values()->all())->toBe(collect([$over->id, $running->id])->sort()->values()->all())
        ->and(TripMember::whereNotNull('latitude')->orWhereNotNull('position_at')->count())->toBe(0);
});

it('is woken at the address the API really has', function () {
    $read = fn (string $path) => @file_get_contents(base_path("../$path"));
    $workflow = $read('.github/workflows/wake-for-cleanup.yml');
    if ($workflow === false) {
        $this->markTestSkipped('Only this folder is here.');
    }

    expect(preg_match("/^app = '(.+)'$/m", $read('fly/api.toml'), $app))->toBe(1)
        ->and($read('fly/api.toml'))->toContain("ODYSSEY_OWN_ADDRESS = 'https://{$app[1]}.fly.dev'")
        ->and($workflow)->toContain("https://{$app[1]}.fly.dev/healthz\n")->toMatch("/cron: '[1-5]?[1-9] \* \* \* \*'/");
});

// Pruning runs after the response has already gone out. If it throws, the caller has been
// served and must never learn about it — so the failure is swallowed deliberately, and this is
// the test that says so rather than leaving it looking like a missing catch.
it('never lets a failed prune escape into a request that already succeeded', function () {
    $broken = Mockery::mock(Repository::class);
    $broken->shouldReceive('add')->andThrow(new RuntimeException('cache is down'));

    $middleware = new PruneExpiredTrips($broken);

    $middleware->terminate(request(), new Response);
})->throwsNoExceptions();
