<?php

use App\Contracts\ContextProvider;
use App\Contracts\GeocodingProvider;
use App\Domain\Coordinates;
use App\Domain\LocalDateTime;
use App\Services\ContextService;
use App\Services\LocationService;

describe('POST /v1/locations/search', function () {
    it('finds a typed place', function () {
        $this->postJson('/v1/locations/search', ['query' => 'Lisbon · Alfama'], bearer())
            ->assertOk()
            ->assertJsonPath('results.0', ['label' => 'Alfama · Lisbon', 'detail' => 'Portugal', 'city' => 'Lisbon', 'lat' => 38.7118, 'lng' => -9.13]);
    });

    it('says which place it is when several share a name', function () {
        $results = $this->postJson('/v1/locations/search', ['query' => 'Springfield'], bearer())->assertOk()->json('results');

        expect(array_unique(array_column($results, 'label')))->toBe(['Springfield'])
            ->and(array_column($results, 'detail'))->toBe(['Illinois, United States', 'Missouri, United States', 'Massachusetts, United States'])
            // and naming the state asks for no choice at all
            ->and($this->postJson('/v1/locations/search', ['query' => 'Springfield, Missouri'], bearer())->json('results.*.detail'))->toBe(['Missouri, United States']);
    });

    it('answers from a cache filled before there was a detail', function () {
        app()->instance(GeocodingProvider::class, new class implements GeocodingProvider
        {
            public function search(string $query): array
            {
                return [['label' => 'Alfama · Lisbon', 'lat' => 38.7118, 'lng' => -9.13]];
            }

            public function reverse(Coordinates $coordinates): ?string
            {
                return null;
            }
        });
        app()->forgetInstance(LocationService::class);

        $this->postJson('/v1/locations/search', ['query' => 'Alfama'], bearer())->assertOk()
            ->assertJsonPath('results.0', ['label' => 'Alfama · Lisbon', 'detail' => null, 'city' => 'Lisbon', 'lat' => 38.7118, 'lng' => -9.13]);
    });

    it('answers 404 when nothing matches', function () {
        $this->postJson('/v1/locations/search', ['query' => 'Atlantis'], bearer())
            ->assertNotFound()
            ->assertJsonPath('error.code', 'location_not_found');
    });

    it('validates the query', function (mixed $query) {
        $this->postJson('/v1/locations/search', ['query' => $query], bearer())
            ->assertStatus(422)
            ->assertJsonStructure(['error' => ['details' => ['query']]]);
    })->with(['too short' => 'a', 'too long' => str_repeat('x', 121), 'missing' => null, 'array' => [['x']]]);
});

describe('POST /v1/locations/reverse', function () {
    it('names a device fix', function () {
        $this->postJson('/v1/locations/reverse', ['lat' => 38.7120, 'lng' => -9.1302], bearer())
            ->assertOk()
            ->assertExactJson(['location' => ['label' => 'Alfama · Lisbon', 'city' => 'Lisbon', 'lat' => 38.712, 'lng' => -9.1302]]);
    });

    it('falls back to coordinates in the middle of nowhere', function () {
        $this->postJson('/v1/locations/reverse', ['lat' => -48.8767, 'lng' => -123.3933], bearer())
            ->assertOk()
            ->assertJsonPath('location.label', '-48.8767, -123.3933')
            ->assertJsonPath('location.city', null);
    });

    it('validates coordinates', function (array $body, string $field) {
        $this->postJson('/v1/locations/reverse', $body, bearer())
            ->assertStatus(422)
            ->assertJsonStructure(['error' => ['details' => [$field]]]);
    })->with([
        [['lng' => 1], 'lat'],
        [['lat' => 1], 'lng'],
        [['lat' => 95, 'lng' => 1], 'lat'],
        [['lat' => 1, 'lng' => 'east'], 'lng'],
    ]);
});

describe('POST /v1/context', function () {
    it('returns weather and daylight for the stat tiles', function () {
        $response = $this->postJson('/v1/context', [
            'location' => ['lat' => 38.7118, 'lng' => -9.13], 'localTime' => '2026-09-20T14:20',
        ], bearer())->assertOk();

        expect($response->json('weather'))->toBe(['temperatureC' => 22, 'temperatureF' => 71.6, 'condition' => 'Clear'])
            ->and($response->json('timeZone'))->toBe('Europe/Lisbon')
            ->and($response->json('daylight.sunset'))->toMatch('/^\d{2}:\d{2}$/')
            ->and($response->json('daylight.remainingMinutes'))->toBeGreaterThan(200)->toBeLessThan(400);
    });

    it('degrades to nulls when weather is unavailable', function () {
        app()->instance(ContextProvider::class, new class implements ContextProvider
        {
            public function conditions(Coordinates $coordinates): array
            {
                return ['temperatureC' => null, 'condition' => null, 'timeZone' => null];
            }
        });
        app()->forgetInstance(ContextService::class);

        $this->postJson('/v1/context', ['location' => ['lat' => 1, 'lng' => 1], 'localTime' => '2026-09-20T14:20'], bearer())
            ->assertOk()
            ->assertJsonPath('weather', null)
            ->assertJsonStructure(['daylight' => ['sunrise', 'sunset', 'remainingMinutes']]);
    });

    it('validates input', function (array $body, string $field) {
        $this->postJson('/v1/context', $body, bearer())
            ->assertStatus(422)
            ->assertJsonStructure(['error' => ['details' => [$field]]]);
    })->with([
        [['localTime' => '2026-09-20T14:20'], 'location.lat'],
        [['location' => ['lat' => 1, 'lng' => 1]], 'localTime'],
        [['location' => ['lat' => 1, 'lng' => 1], 'localTime' => 'now'], 'localTime'],
    ]);
});

describe('daylight', function () {
    $lisbon = new Coordinates(38.7118, -9.13);
    $minutes = fn (string $time) => (int) substr($time, 0, 2) * 60 + (int) substr($time, 3, 2);

    it('computes sunrise and sunset in the real timezone', function () use ($lisbon, $minutes) {
        $daylight = ContextService::daylight($lisbon, LocalDateTime::parse('2026-09-20T14:20'), 'Europe/Lisbon');

        // Equinox in Lisbon (UTC+1 in summer): sunrise ≈ 07:22, sunset ≈ 19:37
        expect($minutes($daylight['sunrise']))->toBeBetween($minutes('07:10'), $minutes('07:35'))
            ->and($minutes($daylight['sunset']))->toBeBetween($minutes('19:25'), $minutes('19:50'))
            ->and($daylight['remainingMinutes'])->toBeBetween(300, 335);
    });

    it('counts the whole day before sunrise and nothing after sunset', function () use ($lisbon) {
        $at = fn (string $time) => ContextService::daylight($lisbon, LocalDateTime::parse("2026-09-20T$time"), 'Europe/Lisbon');

        expect($at('05:00')['remainingMinutes'])->toBeBetween(720, 750)
            ->and($at('22:00')['remainingMinutes'])->toBe(0);
    });

    it('approximates solar time from the longitude without a timezone', function () use ($minutes) {
        $tokyo = ContextService::daylight(new Coordinates(35.6595, 139.7005), LocalDateTime::parse('2026-09-20T12:00'), null);

        expect($minutes($tokyo['sunset']))->toBeBetween($minutes('17:00'), $minutes('18:30'));
    });

    it('returns null during polar day and night', function () {
        $svalbard = new Coordinates(78.22, 15.65);

        expect(ContextService::daylight($svalbard, LocalDateTime::parse('2026-06-21T12:00'), 'Arctic/Longyearbyen'))->toBeNull()
            ->and(ContextService::daylight($svalbard, LocalDateTime::parse('2026-12-21T12:00'), 'Arctic/Longyearbyen'))->toBeNull();
    });
});
