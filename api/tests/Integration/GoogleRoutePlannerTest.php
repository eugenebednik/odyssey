<?php

use App\Domain\Coordinates;
use App\Exceptions\UpstreamException;
use App\Integrations\Google\GoogleRoutes;
use App\Integrations\Mock\EstimatedTravel;
use Illuminate\Http\Client\Factory;
use Illuminate\Http\Client\Request;
use Illuminate\Support\Facades\Http;

$points = [new Coordinates(38.70, -9.14), new Coordinates(38.71, -9.13), new Coordinates(38.69, -9.15)];
$routes = fn () => new GoogleRoutes(app(Factory::class), 'AIza-routes-key', 8, 'en');

it('builds an all-pairs matrix, leaving unroutable pairs empty', function () use ($points, $routes) {
    Http::fake(['routes.googleapis.com/distanceMatrix/*' => Http::response([
        ['originIndex' => 0, 'destinationIndex' => 1, 'duration' => '600s', 'distanceMeters' => 800, 'condition' => 'ROUTE_EXISTS'],
        ['originIndex' => 1, 'destinationIndex' => 0, 'duration' => '660s', 'distanceMeters' => 850, 'condition' => 'ROUTE_EXISTS'],
        ['originIndex' => 0, 'destinationIndex' => 2, 'condition' => 'ROUTE_NOT_FOUND'],
        ['originIndex' => 2, 'destinationIndex' => 2, 'duration' => '0s', 'condition' => 'ROUTE_EXISTS'],
    ])]);

    $matrix = $routes()->fullMatrix($points, 'walk');

    expect($matrix[0][1])->toBe(['minutes' => 10, 'distanceMeters' => 800])
        ->and($matrix[1][0])->toBe(['minutes' => 11, 'distanceMeters' => 850])
        ->and($matrix[0][2])->toBeNull()
        ->and($matrix[2][2])->toBe(['minutes' => 0, 'distanceMeters' => 0]);

    Http::assertSent(fn (Request $r) => count($r->data()['origins']) === 3 && count($r->data()['destinations']) === 3 && $r->data()['travelMode'] === 'WALK');
});

it('asks for one round-trip route through the stops in order', function () use ($points, $routes) {
    Http::fake(['routes.googleapis.com/directions/*' => Http::response(['routes' => [[
        'polyline' => ['encodedPolyline' => '_p~iF~ps|U_ulLnnqC'],
        'legs' => [['duration' => '540s', 'distanceMeters' => 700], ['duration' => '1500s', 'distanceMeters' => 2100], ['duration' => '845s', 'distanceMeters' => 1200]],
    ]]])]);

    $loop = $routes()->loop($points, 'drive');

    expect($loop['encodedPolyline'])->toBe('_p~iF~ps|U_ulLnnqC')
        ->and($loop['legs'])->toBe([
            ['minutes' => 9, 'distanceMeters' => 700], ['minutes' => 25, 'distanceMeters' => 2100], ['minutes' => 14, 'distanceMeters' => 1200],
        ]);

    Http::assertSent(function (Request $r) {
        $body = $r->data();

        return $r->url() === 'https://routes.googleapis.com/directions/v2:computeRoutes'
            && $body['origin'] === $body['destination']
            && count($body['intermediates']) === 2
            && $body['intermediates'][0]['location']['latLng'] === ['latitude' => 38.71, 'longitude' => -9.13]
            && $body['travelMode'] === 'DRIVE'
            && str_contains($r->header('X-Goog-FieldMask')[0], 'routes.polyline.encodedPolyline');
    });
});

it('returns nothing usable when Google finds no route, and raises on errors', function () use ($points, $routes) {
    Http::fake(['*' => Http::sequence()->push(['routes' => []])->push(['error' => ['status' => 'PERMISSION_DENIED']], 403)]);

    expect($routes()->loop($points, 'walk'))->toBeNull()
        ->and(fn () => $routes()->loop($points, 'walk'))->toThrow(UpstreamException::class, 'HTTP 403 PERMISSION_DENIED');
});

it('estimates a matrix and straight legs without any network', function () use ($points) {
    Http::fake();
    $estimate = new EstimatedTravel;

    $matrix = $estimate->fullMatrix($points, 'walk');
    $loop = $estimate->loop($points, 'walk');

    expect($matrix[0][0]['minutes'])->toBe(0)
        ->and($matrix[0][1]['minutes'])->toBe($matrix[1][0]['minutes'])->toBeGreaterThan(10)
        ->and($loop['encodedPolyline'])->toBeNull()
        ->and($loop['legs'])->toHaveCount(3)
        ->and($loop['legs'][2])->toBe($matrix[2][0]);
    Http::assertNothingSent();
});
