<?php

use App\Contracts\TravelTimeProvider;
use App\Domain\Coordinates;
use App\Exceptions\UpstreamException;
use App\Integrations\Google\GoogleRoutes;
use App\Integrations\Mock\EstimatedTravel;
use App\Services\TravelTimeService;
use Illuminate\Http\Client\ConnectionException;
use Illuminate\Http\Client\Factory;
use Illuminate\Http\Client\Request;
use Illuminate\Support\Facades\Http;

function travelBody(array $overrides = []): array
{
    return array_replace([
        'origin' => ['lat' => 38.7118, 'lng' => -9.13],
        'mode' => 'walk',
        'destinations' => [
            ['id' => 'near', 'lat' => 38.7139, 'lng' => -9.1334],
            ['id' => 'far', 'lat' => 38.7300, 'lng' => -9.1500],
        ],
    ], $overrides);
}

function useTravelProvider(TravelTimeProvider $provider): void
{
    app()->instance(TravelTimeProvider::class, $provider);
    app()->forgetInstance(TravelTimeService::class);
}

describe('POST /v1/travel-times', function () {
    it('estimates walking and driving times without a routing key', function () {
        $walk = $this->postJson('/v1/travel-times', travelBody(), bearer())->assertOk();
        $drive = $this->postJson('/v1/travel-times', travelBody(['mode' => 'drive']), bearer())->assertOk();

        expect($walk->json('mode'))->toBe('walk')
            ->and($walk->json('source'))->toBe('estimate')
            ->and(array_column($walk->json('results'), 'id'))->toBe(['far', 'near'])
            ->and($walk->json('results.0'))->toHaveKeys(['id', 'minutes', 'distanceMeters', 'estimated'])
            ->and($walk->json('results.0.estimated'))->toBeTrue();

        $minutes = fn ($response) => collect($response->json('results'))->pluck('minutes', 'id');
        expect($minutes($walk)['far'])->toBeGreaterThan($minutes($walk)['near'])
            ->and($minutes($drive)['far'])->toBeLessThan($minutes($walk)['far'])
            ->and($minutes($drive)['near'])->toBeGreaterThanOrEqual(2);
    });

    it('requires a session', function () {
        $this->postJson('/v1/travel-times', travelBody())->assertStatus(401);
    });

    it('validates input', function (array $overrides, string $field) {
        $this->postJson('/v1/travel-times', travelBody($overrides), bearer())
            ->assertStatus(422)
            ->assertJsonStructure(['error' => ['details' => [$field]]]);
    })->with([
        'unknown mode' => [['mode' => 'teleport'], 'mode'],
        'transit not offered' => [['mode' => 'transit'], 'mode'],
        'no destinations' => [['destinations' => []], 'destinations'],
        'too many destinations' => [['destinations' => array_map(fn ($i) => ['id' => "v$i", 'lat' => 1, 'lng' => 1], range(1, 26))], 'destinations'],
        'duplicate ids' => [['destinations' => [['id' => 'a', 'lat' => 1, 'lng' => 1], ['id' => 'a', 'lat' => 2, 'lng' => 2]]], 'destinations.0.id'],
        'bad coordinate' => [['destinations' => [['id' => 'a', 'lat' => 99, 'lng' => 1]]], 'destinations.0.lat'],
        'missing id' => [['destinations' => [['lat' => 1, 'lng' => 1]]], 'destinations.0.id'],
        'bad origin' => [['origin' => ['lat' => 'x', 'lng' => 1]], 'origin.lat'],
    ]);

    it('falls back to estimates when routing fails, without caching them', function () {
        $provider = new class implements TravelTimeProvider
        {
            public int $calls = 0;

            public function name(): string
            {
                return 'google';
            }

            public function matrix(Coordinates $origin, string $mode, array $destinations): array
            {
                $this->calls++;
                throw new UpstreamException('routes', 'HTTP 403');
            }
        };
        useTravelProvider($provider);

        $response = $this->postJson('/v1/travel-times', travelBody(), bearer())->assertOk();
        $this->postJson('/v1/travel-times', travelBody(), bearer())->assertOk();

        expect($response->json('source'))->toBe('estimate')
            ->and($response->json('results'))->toHaveCount(2)
            ->and($provider->calls)->toBe(2);
    });

    it('caches routed times per origin, mode and destination set', function () {
        $provider = new class implements TravelTimeProvider
        {
            public int $calls = 0;

            public function name(): string
            {
                return 'google';
            }

            public function matrix(Coordinates $origin, string $mode, array $destinations): array
            {
                $this->calls++;

                // "far" has no route: it must still come back, as an estimate.
                return ['near' => ['minutes' => 7, 'distanceMeters' => 520]];
            }
        };
        useTravelProvider($provider);
        $headers = bearer();

        $first = $this->postJson('/v1/travel-times', travelBody(), $headers)->assertOk();
        $this->postJson('/v1/travel-times', travelBody(['destinations' => array_reverse(travelBody()['destinations'])]), $headers);
        expect($provider->calls)->toBe(1);

        $results = collect($first->json('results'))->keyBy('id');
        expect($first->json('source'))->toBe('google')
            ->and($results['near'])->toBe(['id' => 'near', 'minutes' => 7, 'distanceMeters' => 520, 'estimated' => false])
            ->and($results['far']['estimated'])->toBeTrue();

        $this->postJson('/v1/travel-times', travelBody(['mode' => 'drive']), $headers);
        $this->postJson('/v1/travel-times', travelBody(['origin' => ['lat' => 38.75, 'lng' => -9.13]]), $headers);
        expect($provider->calls)->toBe(3);
    });
});

describe('GoogleRoutes', function () {
    $routes = fn () => new GoogleRoutes(app(Factory::class), 'AIza-routes-key', 8, 'en');
    $origin = new Coordinates(38.7118, -9.13);
    $destinations = ['a' => new Coordinates(38.7139, -9.1334), 'b' => new Coordinates(38.73, -9.15), 'c' => new Coordinates(10, 10)];

    it('asks for a one-to-many matrix and maps it back to venue ids', function () use ($routes, $origin, $destinations) {
        Http::fake(['routes.googleapis.com/*' => Http::response([
            ['originIndex' => 0, 'destinationIndex' => 1, 'duration' => '1260s', 'distanceMeters' => 2890, 'condition' => 'ROUTE_EXISTS'],
            ['originIndex' => 0, 'destinationIndex' => 0, 'duration' => '395s', 'distanceMeters' => 480, 'condition' => 'ROUTE_EXISTS'],
            ['originIndex' => 0, 'destinationIndex' => 2, 'condition' => 'ROUTE_NOT_FOUND'],
        ])]);

        expect($routes()->matrix($origin, 'drive', $destinations))->toBe([
            'b' => ['minutes' => 21, 'distanceMeters' => 2890],
            'a' => ['minutes' => 7, 'distanceMeters' => 480],
        ]);

        Http::assertSent(function (Request $request) {
            $body = $request->data();

            return $request->url() === 'https://routes.googleapis.com/distanceMatrix/v2:computeRouteMatrix'
                && $request->hasHeader('X-Goog-Api-Key', 'AIza-routes-key')
                && str_contains($request->header('X-Goog-FieldMask')[0], 'duration')
                && $body['travelMode'] === 'DRIVE'
                && $body['routingPreference'] === 'TRAFFIC_UNAWARE'
                && count($body['origins']) === 1
                && count($body['destinations']) === 3
                && $body['destinations'][0]['waypoint']['location']['latLng'] === ['latitude' => 38.7139, 'longitude' => -9.1334];
        });
    });

    it('sends no routing preference for walking', function () use ($routes, $origin, $destinations) {
        Http::fake(['*' => Http::response([])]);

        expect($routes()->matrix($origin, 'walk', $destinations))->toBe([]);
        Http::assertSent(fn (Request $r) => $r->data()['travelMode'] === 'WALK' && ! array_key_exists('routingPreference', $r->data()));
    });

    it('makes no call without destinations', function () use ($routes, $origin) {
        Http::fake();

        expect($routes()->matrix($origin, 'walk', []))->toBe([]);
        Http::assertNothingSent();
    });

    it('raises upstream errors', function (Closure $fake, string $message) use ($routes, $origin, $destinations) {
        Http::fake(['*' => $fake]);

        expect(fn () => $routes()->matrix($origin, 'walk', $destinations))->toThrow(UpstreamException::class, $message);
    })->with([
        'api not enabled' => [fn () => Http::response(['error' => ['status' => 'PERMISSION_DENIED']], 403), 'HTTP 403 PERMISSION_DENIED'],
        'timeout' => [fn () => throw new ConnectionException('timed out'), 'Connection failed'],
    ]);
});

it('estimates sensibly', function () {
    $estimate = (new EstimatedTravel)->matrix(new Coordinates(0, 0), 'walk', ['x' => new Coordinates(0, 0.009)]); // ≈ 1 km east

    expect($estimate['x']['distanceMeters'])->toBeBetween(1250, 1350)
        ->and($estimate['x']['minutes'])->toBeBetween(15, 17)
        ->and((new EstimatedTravel)->matrix(new Coordinates(0, 0), 'drive', ['x' => new Coordinates(0, 0)])['x']['minutes'])->toBe(2);
});

it('uses Google Routes when a key is present and routing is enabled', function () {
    config(['odyssey.provider_mode' => 'auto', 'odyssey.google.maps_key' => 'AIza-x']);
    app()->forgetInstance(TravelTimeProvider::class);
    expect(app(TravelTimeProvider::class))->toBeInstanceOf(GoogleRoutes::class);

    config(['odyssey.google.routes_enabled' => false]);
    app()->forgetInstance(TravelTimeProvider::class);
    expect(app(TravelTimeProvider::class))->toBeInstanceOf(EstimatedTravel::class);
});
