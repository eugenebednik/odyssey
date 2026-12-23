<?php

namespace App\Services;

use App\Contracts\GeocodingProvider;
use App\Domain\Coordinates;
use Illuminate\Support\Str;

class LocationService
{
    public function __construct(
        private readonly GeocodingProvider $geocoder,
        private readonly ResponseCache $cache,
        private readonly int $coordinatePrecision,
    ) {}

    /** @return list<array{label: string, detail: ?string, city: ?string, lat: float, lng: float}> */
    public function search(string $query): array
    {
        $normalised = Str::lower(Str::squish($query));

        $results = $this->cache->remember(
            'geocode',
            ['search', $normalised],
            fn () => $this->geocoder->search($normalised),
            fn (array $results) => $results !== [],
        );

        return array_map(fn (array $result) => [
            'label' => $result['label'],
            'detail' => $result['detail'] ?? null, // an answer kept from before there was one has none
            'city' => self::city($result['label']),
            'lat' => $result['lat'],
            'lng' => $result['lng'],
        ], $results);
    }

    /** Labels are "Neighbourhood · City" or just "City": the town is the last part. */
    private static function city(?string $label): ?string
    {
        if ($label === null || $label === '') {
            return null;
        }

        $parts = explode(' · ', $label);

        return trim((string) end($parts)) ?: null;
    }

    /** @return array{label: string, city: ?string, lat: float, lng: float} */
    public function reverse(Coordinates $coordinates): array
    {
        $cached = $this->cache->remember(
            'geocode',
            ['reverse', $coordinates->rounded($this->coordinatePrecision)->toArray()],
            fn () => ['label' => $this->geocoder->reverse($coordinates)],
            fn (array $value) => $value['label'] !== null,
        );

        return [
            'label' => $cached['label'] ?? sprintf('%.4f, %.4f', $coordinates->lat, $coordinates->lng),
            'city' => self::city($cached['label'] ?? null),
            'lat' => $coordinates->lat,
            'lng' => $coordinates->lng,
        ];
    }
}
