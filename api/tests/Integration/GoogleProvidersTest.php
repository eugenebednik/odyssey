<?php

use App\Domain\Coordinates;
use App\Exceptions\UpstreamException;
use App\Integrations\Google\GoogleGeocoder;
use App\Integrations\Google\GooglePlaces;
use App\Integrations\Google\GoogleWeather;
use Illuminate\Http\Client\ConnectionException;
use Illuminate\Http\Client\Factory;
use Illuminate\Http\Client\Request;
use Illuminate\Support\Facades\Http;

const MAPS_KEY = 'AIza-test-key';

function googlePlace(array $overrides = []): array
{
    return array_replace_recursive([
        'id' => 'ChIJ-museum',
        'displayName' => ['text' => 'Museu do Fado'],
        'primaryTypeDisplayName' => ['text' => 'Museum'],
        'types' => ['museum', 'tourist_attraction'],
        'formattedAddress' => 'Largo do Chafariz de Dentro 1, Lisboa',
        'location' => ['latitude' => 38.7111, 'longitude' => -9.1278],
        'rating' => 4.4,
        'userRatingCount' => 5123,
        'priceLevel' => 'PRICE_LEVEL_INEXPENSIVE',
        'regularOpeningHours' => ['periods' => daily(10, 18)],
        'editorialSummary' => ['text' => 'Museum dedicated to fado music.'],
        'googleMapsUri' => 'https://maps.google.com/?cid=1',
        'websiteUri' => 'https://www.museudofado.pt',
        'businessStatus' => 'OPERATIONAL',
    ], $overrides);
}

describe('GooglePlaces', function () {
    $places = fn () => new GooglePlaces(app(Factory::class), MAPS_KEY, 8, 'en');
    $center = new Coordinates(38.7118, -9.13);

    it('searches concurrently with a field mask and a location bias', function () use ($places, $center) {
        Http::fake(['places.googleapis.com/*' => Http::response(['places' => [googlePlace()]])]);

        $found = $places()->searchMany(['museum', 'art gallery'], $center, 2000, 20);

        expect($found)->toHaveCount(2);
        $place = $found[0];
        expect($place->id)->toBe('ChIJ-museum')
            ->and($place->name)->toBe('Museu do Fado')
            ->and($place->kind)->toBe('Museum')
            ->and($place->location->lat)->toBe(38.7111)
            ->and($place->rating)->toBe(4.4)
            ->and($place->ratingCount)->toBe(5123)
            ->and($place->priceLevel)->toBe(1)
            ->and($place->regularPeriods)->toHaveCount(7)
            ->and($place->currentPeriods)->toBeNull()
            ->and($place->editorialSummary)->toBe('Museum dedicated to fado music.')
            ->and($place->websiteUrl)->toBe('https://www.museudofado.pt');

        Http::assertSentCount(2);
        Http::assertSent(function (Request $request) {
            $body = $request->data();

            return $request->url() === 'https://places.googleapis.com/v1/places:searchText'
                && $request->hasHeader('X-Goog-Api-Key', MAPS_KEY)
                && str_contains($request->header('X-Goog-FieldMask')[0], 'places.regularOpeningHours.periods')
                && str_contains($request->header('X-Goog-FieldMask')[0], 'places.reviews.text.text')
                && ! str_contains($request->header('X-Goog-FieldMask')[0], 'photos')
                && $body['textQuery'] === 'museum'
                && ! array_key_exists('locationBias', $body)
                && abs($body['locationRestriction']['rectangle']['low']['latitude'] - (38.7118 - 2000 / 111320)) < 1e-9
                && $body['locationRestriction']['rectangle']['high']['longitude'] > -9.13
                && $body['locationRestriction']['rectangle']['low']['longitude'] < -9.13;
        });
    });

    it('keeps short excerpts of positive reviews and a review summary, but never caches them', function () use ($places, $center) {
        Http::fake(['*' => Http::response(['places' => [googlePlace([
            'reviews' => [
                ['rating' => 5, 'text' => ['text' => "The smoked   meat sandwich is unreal.\nGet the cherry cola too."]],
                ['rating' => 2, 'text' => ['text' => 'Cold fries, rude staff.']],
                ['rating' => 4, 'text' => ['text' => str_repeat('long ', 200)]],
                ['rating' => 5],
            ],
            'reviewSummary' => ['text' => ['text' => 'People rave about the smoked meat.']],
        ])]])]);

        $place = $places()->searchMany(['deli'], $center, 2000, 20)[0];

        expect($place->reviews)->toHaveCount(2)
            ->and($place->reviews[0])->toBe('The smoked meat sandwich is unreal. Get the cherry cola too.')
            ->and(mb_strlen($place->reviews[1]))->toBe(280)
            ->and($place->reviewSummary)->toBe('People rave about the smoked meat.')
            ->and($place->toArray())->not->toHaveKeys(['reviews', 'reviewSummary']);
    });

    it('skips closed businesses and malformed entries', function () use ($places, $center) {
        Http::fake(['*' => Http::response(['places' => [
            googlePlace(['id' => 'gone', 'businessStatus' => 'CLOSED_PERMANENTLY']),
            googlePlace(['id' => 'paused', 'businessStatus' => 'CLOSED_TEMPORARILY']),
            ['id' => 'no-location', 'displayName' => ['text' => 'Nowhere']],
            ['displayName' => ['text' => 'No id'], 'location' => ['latitude' => 1, 'longitude' => 1]],
            googlePlace(['id' => 'ok', 'priceLevel' => 'PRICE_LEVEL_UNSPECIFIED']),
        ]])]);

        $found = $places()->searchMany(['museum'], $center, 2000, 20);

        expect(array_map(fn ($p) => $p->id, $found))->toBe(['ok'])->and($found[0]->priceLevel)->toBeNull();
    });

    it('restricts to the radar bounding box at any size and caps the page size', function () use ($places, $center) {
        Http::fake(['*' => Http::response(['places' => []])]);

        $places()->searchMany(['park'], $center, 160_934, 99); // 100 miles

        Http::assertSent(function (Request $r) {
            $box = $r->data()['locationRestriction']['rectangle'];

            return $r->data()['pageSize'] === 20
                && round($box['high']['latitude'] - $box['low']['latitude'], 2) === 2.89   // ≈ 322 km tall
                && $box['high']['longitude'] - $box['low']['longitude'] > 3.5;             // wider in degrees at 38°N
        });
    });

    it('builds sane boxes at the poles and across the antimeridian', function () {
        $fiji = GooglePlaces::boundingBox(new Coordinates(-17.7, 179.9), 50_000);
        expect($fiji['low']['longitude'])->toBeGreaterThan(179)->and($fiji['high']['longitude'])->toBeLessThan(-179);

        $pole = GooglePlaces::boundingBox(new Coordinates(89.9, 10), 100_000);
        expect($pole['high']['latitude'])->toBe(90.0)
            ->and($pole['low']['longitude'])->toBe(-180.0)
            ->and($pole['high']['longitude'])->toBe(180.0);
    });

    it('tolerates partial failure but not total failure', function () use ($places, $center) {
        Http::fake(['*' => Http::sequence()
            ->push(['places' => [googlePlace()]])
            ->push(['error' => ['status' => 'RESOURCE_EXHAUSTED']], 429)]);
        expect($places()->searchMany(['a', 'b'], $center, 2000, 20))->toHaveCount(1);
    });

    it('fails when every search fails', function () use ($places, $center) {
        Http::fake(['*' => Http::response(['error' => ['status' => 'PERMISSION_DENIED']], 403)]);
        expect(fn () => $places()->searchMany(['a', 'b'], $center, 2000, 20))
            ->toThrow(UpstreamException::class, 'HTTP 403 PERMISSION_DENIED');
    });

    it('makes no request without queries', function () use ($places, $center) {
        Http::fake();

        expect($places()->searchMany([], $center, 2000, 20))->toBe([]);
        Http::assertNothingSent();
    });
});

describe('GoogleGeocoder', function () {
    $geocoder = fn () => new GoogleGeocoder(app(Factory::class), MAPS_KEY, 8, 'en');
    $component = fn (string $name, string ...$types) => ['long_name' => $name, 'types' => $types];

    it('geocodes typed places into short labels', function () use ($geocoder, $component) {
        Http::fake(['maps.googleapis.com/*' => Http::response(['status' => 'OK', 'results' => [[
            'formatted_address' => 'Alfama, Lisbon, Portugal',
            'geometry' => ['location' => ['lat' => 38.7118, 'lng' => -9.13]],
            'address_components' => [$component('Alfama', 'neighborhood', 'political'), $component('Lisbon', 'locality', 'political')],
        ], [
            'formatted_address' => 'Somewhere without components',
            'geometry' => ['location' => ['lat' => 1.5, 'lng' => 2.5]],
        ]]])]);

        expect($geocoder()->search('alfama'))->toBe([
            ['label' => 'Alfama · Lisbon', 'detail' => null, 'lat' => 38.7118, 'lng' => -9.13],
            ['label' => 'Somewhere without components', 'detail' => null, 'lat' => 1.5, 'lng' => 2.5],
        ]);

        Http::assertSent(fn (Request $r) => $r['address'] === 'alfama' && $r['key'] === MAPS_KEY && $r['language'] === 'en');
    });

    it('returns at most five results and an empty list for no match', function () use ($geocoder) {
        $result = fn (int $i) => ['formatted_address' => "X $i", 'geometry' => ['location' => ['lat' => 1, 'lng' => $i]]];
        Http::fake(['*' => Http::sequence()
            ->push(['status' => 'OK', 'results' => array_map($result, range(1, 9))])
            ->push(['status' => 'ZERO_RESULTS', 'results' => []])]);

        expect($geocoder()->search('x'))->toHaveCount(5)->and($geocoder()->search('atlantis'))->toBe([]);
    });

    // The shape of a real answer to "Springfield": the state and the country are components of each.
    $town = fn (string $name, string $county, string $state, float $lat, string $country = 'United States') => [
        'formatted_address' => "$name, $state, $country ($lat)",
        'geometry' => ['location' => ['lat' => $lat, 'lng' => -89.65]],
        'address_components' => array_values(array_filter([
            $component($name, 'locality', 'political'), $county === '' ? null : $component($county, 'administrative_area_level_2', 'political'),
            $component($state, 'administrative_area_level_1', 'political'), $component($country, 'country', 'political'),
        ])),
    ];

    it('says which of several places with one name it is', function () use ($geocoder, $town) {
        Http::fake(['*' => Http::response(['status' => 'OK', 'results' => [
            $town('Springfield', 'Sangamon County', 'Illinois', 39.78), $town('Springfield', 'Greene County', 'Missouri', 37.2),
        ]])]);

        expect($geocoder()->search('springfield'))->toBe([
            ['label' => 'Springfield', 'detail' => 'Illinois, United States', 'lat' => 39.78, 'lng' => -89.65],
            ['label' => 'Springfield', 'detail' => 'Missouri, United States', 'lat' => 37.2, 'lng' => -89.65],
        ]);
    });

    it('goes on to the county, then to the whole address, until no two read the same', function () use ($geocoder, $town) {
        Http::fake(['*' => Http::response(['status' => 'OK', 'results' => [
            $town('Georgetown', 'Kent County', 'Delaware', 1.0), $town('Georgetown', 'Sussex County', 'Delaware', 2.0), // told apart by the county
            $town('Georgetown', '', 'Ohio', 3.0), $town('Georgetown', '', 'Ohio', 4.0),                                 // only by the address
            $town('Georgetown', '', 'Ohio', 4.0),                                                                       // not at all: once is enough
            $town('Georgetown', 'Scott County', 'Kentucky', 5.0),
        ]])]);

        expect(array_column($geocoder()->search('georgetown'), 'detail'))->toBe([
            'Kent County, Delaware, United States', 'Sussex County, Delaware, United States',
            'Georgetown, Ohio, United States (3)', 'Georgetown, Ohio, United States (4)', 'Kentucky, United States',
        ]);
    });

    it('does not say the label again', function () use ($geocoder, $town) {
        Http::fake(['*' => Http::sequence()
            ->push(['status' => 'OK', 'results' => [$town('New York', 'New York County', 'New York', 40.7)]])
            ->push(['status' => 'OK', 'results' => [$town('Singapore', '', 'Singapore', 1.35, 'Singapore')]])]);

        expect($geocoder()->search('new york')[0]['detail'])->toBe('United States')
            ->and($geocoder()->search('singapore')[0]['detail'])->toBeNull();
    });

    it('reverse geocodes by merging components across results', function () use ($geocoder, $component) {
        Http::fake(['*' => Http::response(['status' => 'OK', 'results' => [
            ['formatted_address' => 'R. de São Miguel 1', 'address_components' => [$component('Lisbon', 'locality')]],
            ['formatted_address' => 'Alfama', 'address_components' => [$component('Alfama', 'neighborhood')]],
        ]])]);

        expect($geocoder()->reverse(new Coordinates(38.7118, -9.13)))->toBe('Alfama · Lisbon');
        Http::assertSent(fn (Request $r) => $r['latlng'] === '38.7118,-9.13');
    });

    it('names the district in Japan, never the block or the building', function (array $parts, string $label) use ($geocoder, $component) {
        Http::fake(['*' => Http::response(['status' => 'OK', 'results' => [['address_components' => array_map(fn (array $part) => $component(...$part), $parts)]]])]);

        expect($geocoder()->reverse(new Coordinates(35.7141, 139.7774)))->toBe($label);
    })->with([
        // As Google answers for Ueno, Kiyomizu and an address without a district, in that order.
        'Tokyo' => [[['1', 'political', 'sublocality', 'sublocality_level_4'], ['7-chōme', 'political', 'sublocality', 'sublocality_level_3'], ['Ueno', 'political', 'sublocality', 'sublocality_level_2'], ['Taito City', 'locality', 'political']], 'Ueno · Taito City'],
        'Kyoto' => [[['1-chōme', 'political', 'sublocality', 'sublocality_level_3'], ['Kiyomizu', 'political', 'sublocality', 'sublocality_level_2'], ['Higashiyama Ward', 'political', 'sublocality', 'sublocality_level_1'], ['Kyoto', 'locality', 'political']], 'Higashiyama Ward · Kyoto'],
        'only a block' => [[['24', 'political', 'sublocality', 'sublocality_level_4'], ['Shibuya', 'locality', 'political']], 'Shibuya'],
    ]);

    it('labels with the city alone, or nothing at all', function () use ($geocoder, $component) {
        Http::fake(['*' => Http::sequence()
            ->push(['status' => 'OK', 'results' => [['address_components' => [$component('Porto', 'locality'), $component('Porto', 'sublocality')]]]])
            ->push(['status' => 'ZERO_RESULTS', 'results' => []])]);

        expect($geocoder()->reverse(new Coordinates(41.14, -8.61)))->toBe('Porto')
            ->and($geocoder()->reverse(new Coordinates(0, 0)))->toBeNull();
    });

    it('never leaks the key-bearing URL in errors', function (Closure $fake) use ($geocoder) {
        Http::fake(['*' => $fake]);

        expect(fn () => $geocoder()->search('lisbon'))->toThrow(function (UpstreamException $e) {
            $all = $e->getMessage().($e->getPrevious()?->getMessage() ?? '');
            expect($all)->not->toContain(MAPS_KEY)->not->toContain('maps.googleapis.com');
        });
    })->with([
        'denied' => [fn () => Http::response(['status' => 'REQUEST_DENIED', 'error_message' => 'bad key '.MAPS_KEY])],
        'http 500' => [fn () => Http::response('oops', 500)],
        'timeout' => [fn () => throw new ConnectionException('cURL error 28 for https://maps.googleapis.com/?key='.MAPS_KEY)],
    ]);
});

describe('GoogleWeather', function () {
    $weather = fn () => new GoogleWeather(app(Factory::class), MAPS_KEY, 8, 'en');
    $here = new Coordinates(38.7118, -9.13);

    it('reads current conditions', function () use ($weather, $here) {
        Http::fake(['weather.googleapis.com/*' => Http::response([
            'temperature' => ['degrees' => 21.84, 'unit' => 'CELSIUS'],
            'weatherCondition' => ['description' => ['text' => 'Partly cloudy']],
            'timeZone' => ['id' => 'Europe/Lisbon'],
        ])]);

        expect($weather()->conditions($here))->toBe(['temperatureC' => 21.8, 'condition' => 'Partly cloudy', 'timeZone' => 'Europe/Lisbon']);
        Http::assertSent(fn (Request $r) => $r['location.latitude'] == 38.7118 && $r['unitsSystem'] === 'METRIC');
    });

    it('degrades to nulls instead of failing the screen', function (Closure $fake) use ($weather, $here) {
        Http::fake(['*' => $fake]);

        expect($weather()->conditions($here))->toBe(['temperatureC' => null, 'condition' => null, 'timeZone' => null]);
    })->with([
        'api disabled' => [fn () => Http::response(['error' => ['status' => 'PERMISSION_DENIED']], 403)],
        'timeout' => [fn () => throw new ConnectionException('timed out')],
    ]);

    // Google may still call India "Asia/Calcutta". Without a zone the clients judge opening hours
    // there by the clock of whoever is looking.
    it('knows a time zone by its older name too', function (string $zone) use ($weather, $here) {
        Http::fake(['*' => Http::response(['temperature' => ['degrees' => 20], 'timeZone' => ['id' => $zone]])]);

        expect($weather()->conditions($here)['timeZone'])->toBe($zone);
    })->with(['Asia/Calcutta', 'Europe/Kiev', 'America/Buenos_Aires']);

    it('ignores a bogus timezone id', function () use ($weather, $here) {
        Http::fake(['*' => Http::response(['temperature' => ['degrees' => 20], 'timeZone' => ['id' => 'Mars/Olympus']])]);

        expect($weather()->conditions($here)['timeZone'])->toBeNull();
    });
});
