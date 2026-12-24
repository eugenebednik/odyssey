<?php

use App\Contracts\ContextProvider;
use App\Contracts\GeocodingProvider;
use App\Contracts\PlacesProvider;
use App\Domain\Coordinates;
use App\Integrations\Mock\MockPlaces;
use App\Services\ContextService;
use App\Services\LocationService;
use App\Services\ResponseCache;
use App\Services\VenueSearchService;
use Illuminate\Cache\ArrayStore;
use Illuminate\Cache\Repository;
use Illuminate\Contracts\Cache\Factory as CacheFactory;
use Illuminate\Support\Carbon;

/** A places provider that counts how often the expensive call happens. */
function countingPlaces(): object
{
    $places = new class extends MockPlaces
    {
        public int $calls = 0;

        public function searchMany(array $textQueries, Coordinates $center, int $radiusMeters, int $pageSize): array
        {
            $this->calls++;

            return parent::searchMany($textQueries, $center, $radiusMeters, $pageSize);
        }
    };

    app()->instance(PlacesProvider::class, $places);
    app()->forgetInstance(VenueSearchService::class);

    return $places;
}

function rebuildCache(): void
{
    foreach ([ResponseCache::class, VenueSearchService::class, LocationService::class, ContextService::class] as $service) {
        app()->forgetInstance($service);
    }
}

it('serves identical searches from the cache', function () {
    $places = countingPlaces();

    $first = search()->assertOk()->json();
    $second = search()->assertOk()->json();

    expect($places->calls)->toBe(1)->and($second)->toBe($first);
});

it('treats GPS jitter, case and whitespace as the same request', function () {
    $places = countingPlaces();

    search(['location' => ['lat' => 38.71180, 'lng' => -9.13000], 'query' => 'Show me museums']);
    search(['location' => ['lat' => 38.71221, 'lng' => -9.13041], 'query' => '  show   me MUSEUMS ']);

    expect($places->calls)->toBe(1);
});

it('answers both time formats from one cached search', function () {
    $places = countingPlaces();

    expect(search(['timeFormat' => '12h'])->json('summary'))->toEndWith('2:20 PM.')
        ->and(search(['timeFormat' => '24h'])->json('summary'))->toEndWith('14:20.')
        ->and($places->calls)->toBe(1);
});

it('recomputes opening status and distance on a cache hit', function () {
    $places = countingPlaces();

    // Same 15-minute slot, 14 minutes apart: the first is 91 minutes before closing.
    $early = collect(search(['query' => 'hungry', 'localTime' => '2026-09-20T18:30'])->json('venues'))->firstWhere('name', 'Market Hall');
    $later = collect(search(['query' => 'hungry', 'localTime' => '2026-09-20T18:44'])->json('venues'))->firstWhere('name', 'Market Hall');

    expect($places->calls)->toBe(1)
        ->and($early['hours']['status'])->toBe('closing_soon')
        ->and($later['hours']['statusText'])->toBe('Closing soon · 20:00');

    $moved = collect(search(['query' => 'hungry', 'localTime' => '2026-09-20T18:44', 'location' => ['lat' => 38.71215]])->json('venues'))
        ->firstWhere('name', 'Market Hall');

    expect($places->calls)->toBe(1)->and($moved['distanceMeters'])->not->toBe($later['distanceMeters']);
});

it('misses the cache when something meaningful changes', function (array $change) {
    $places = countingPlaces();

    search();
    search($change);

    expect($places->calls)->toBe(2);
})->with([
    'query' => [['query' => 'I am hungry']],
    'radius' => [['radius' => ['value' => 3]]],
    'unit' => [['radius' => ['unit' => 'mi']]],
    'limit' => [['limit' => 3]],
    'different place' => [['location' => ['lat' => 41.1407, 'lng' => -8.611]]],
    'next time slot' => [['localTime' => '2026-09-20T14:30']],
    'another day' => [['localTime' => '2026-09-21T14:20']],
]);

it('expires cached searches after the configured TTL', function () {
    $places = countingPlaces();

    search();
    Carbon::setTestNow(now()->addSeconds(899));
    search();
    expect($places->calls)->toBe(1);

    Carbon::setTestNow(now()->addSeconds(2));
    search();
    expect($places->calls)->toBe(2);
});

it('can be tuned or switched off through configuration', function () {
    config(['odyssey.cache.enabled' => false]);
    rebuildCache();
    $places = countingPlaces();
    search();
    search();
    expect($places->calls)->toBe(2);

    config(['odyssey.cache.enabled' => true, 'odyssey.cache.ttl.search' => 0]);
    rebuildCache();
    $places = countingPlaces();
    search();
    search();
    expect($places->calls)->toBe(2);

    config(['odyssey.cache.ttl.search' => 60, 'odyssey.cache.time_bucket_minutes' => 60]);
    rebuildCache();
    $places = countingPlaces();
    search(['localTime' => '2026-09-20T14:05']);
    search(['localTime' => '2026-09-20T14:55']);
    expect($places->calls)->toBe(1);
});

/** Replace the cache behind ResponseCache with one the test controls. */
function useCacheFactory(CacheFactory $factory): void
{
    rebuildCache();
    app()->instance(ResponseCache::class, new ResponseCache($factory, config('odyssey.cache')));
}

it('stores nothing that identifies a person', function () {
    $store = new class extends ArrayStore
    {
        public function dump(): array
        {
            return $this->storage;
        }
    };
    useCacheFactory(new class($store) implements CacheFactory
    {
        public function __construct(private ArrayStore $arrayStore) {}

        public function store($name = null)
        {
            return new Repository($this->arrayStore);
        }
    });

    $headers = bearer();
    $this->withServerVariables(['REMOTE_ADDR' => '203.0.113.9'])
        ->postJson('/v1/venues/search', searchBody(), $headers)->assertOk();

    $entries = $store->dump();
    expect($entries)->toHaveCount(1);

    foreach (array_keys($entries) as $key) {
        expect($key)->toMatch('/^ody:v1:search:[a-f0-9]{64}$/');
    }

    expect(serialize($entries))
        ->not->toContain('203.0.113.9')
        ->not->toContain(substr($headers['Authorization'], 7))
        ->not->toContain('Show me museums')
        ->not->toContain('Alfama');
});

it('keeps working when the cache store is down', function () {
    useCacheFactory(new class implements CacheFactory
    {
        public function store($name = null)
        {
            throw new RuntimeException('redis is down');
        }
    });

    search()->assertOk()->assertJsonCount(4, 'venues');
});

it('caches geocoding, but not failed lookups', function () {
    $geocoder = new class implements GeocodingProvider
    {
        public array $calls = ['search' => 0, 'reverse' => 0];

        public function search(string $query): array
        {
            $this->calls['search']++;

            return $query === 'nowhere' ? [] : [['label' => 'Alfama · Lisbon', 'lat' => 38.7118, 'lng' => -9.13]];
        }

        public function reverse(Coordinates $coordinates): ?string
        {
            $this->calls['reverse']++;

            return 'Alfama · Lisbon';
        }
    };
    app()->instance(GeocodingProvider::class, $geocoder);
    app()->forgetInstance(LocationService::class);
    $headers = bearer();

    $this->postJson('/v1/locations/search', ['query' => 'Lisbon Alfama'], $headers)->assertOk();
    $this->postJson('/v1/locations/search', ['query' => ' lisbon  ALFAMA '], $headers)->assertOk();
    expect($geocoder->calls['search'])->toBe(1);

    $this->postJson('/v1/locations/search', ['query' => 'nowhere'], $headers)->assertNotFound();
    $this->postJson('/v1/locations/search', ['query' => 'nowhere'], $headers)->assertNotFound();
    expect($geocoder->calls['search'])->toBe(3);

    $this->postJson('/v1/locations/reverse', ['lat' => 38.71181, 'lng' => -9.13001], $headers)->assertOk();
    $exact = $this->postJson('/v1/locations/reverse', ['lat' => 38.71222, 'lng' => -9.13044], $headers)->assertOk();
    expect($geocoder->calls['reverse'])->toBe(1)
        // the caller's own coordinates come back, not the cached neighbour's
        ->and($exact->json('location.lat'))->toBe(38.71222);
});

it('caches weather per ~1 km cell', function () {
    $provider = new class implements ContextProvider
    {
        public int $calls = 0;

        public function conditions(Coordinates $coordinates): array
        {
            $this->calls++;

            return ['temperatureC' => 19.5, 'condition' => 'Cloudy', 'timeZone' => 'Europe/Lisbon'];
        }
    };
    app()->instance(ContextProvider::class, $provider);
    app()->forgetInstance(ContextService::class);
    $headers = bearer();

    $body = fn (float $lat) => ['location' => ['lat' => $lat, 'lng' => -9.13], 'localTime' => '2026-09-20T14:20'];
    $this->postJson('/v1/context', $body(38.7118), $headers)->assertOk();
    $this->postJson('/v1/context', $body(38.7141), $headers)->assertOk();
    $this->postJson('/v1/context', $body(38.9000), $headers)->assertOk();

    expect($provider->calls)->toBe(2);
});

it('does not keep an answer without the clock at the place', function () {
    $provider = new class implements ContextProvider
    {
        public ?string $timeZone = null;

        public function conditions(Coordinates $coordinates): array
        {
            return ['temperatureC' => 19.5, 'condition' => 'Cloudy', 'timeZone' => $this->timeZone];
        }
    };
    app()->instance(ContextProvider::class, $provider);
    app()->forgetInstance(ContextService::class);
    $ask = fn () => $this->postJson('/v1/context', ['location' => ['lat' => 38.7118, 'lng' => -9.13], 'localTime' => '2026-09-20T14:20'], bearer())->assertOk();

    $ask()->assertJsonPath('timeZone', null)->assertJsonPath('weather.temperatureC', 19.5);
    $provider->timeZone = 'Europe/Lisbon';
    $ask()->assertJsonPath('timeZone', 'Europe/Lisbon');
});
