<?php

namespace App\Integrations\Mock;

use App\Contracts\GeocodingProvider;
use App\Domain\Coordinates;
use Illuminate\Support\Str;

/** A tiny gazetteer for keyless local development. */
class MockGeocoder implements GeocodingProvider
{
    private const PLACES = [
        ['Alfama · Lisbon', 38.7118, -9.1300],
        ['Ribeira · Porto', 41.1407, -8.6110],
        ['Gràcia · Barcelona', 41.4036, 2.1560],
        ['Soho · London', 51.5136, -0.1365],
        ['Le Marais · Paris', 48.8590, 2.3622],
        ['Mitte · Berlin', 52.5200, 13.4050],
        ['Trastevere · Rome', 41.8896, 12.4700],
        ['Jordaan · Amsterdam', 52.3740, 4.8830],
        ['SoHo · New York', 40.7233, -74.0030],
        ['Mission District · San Francisco', 37.7599, -122.4148],
        ['Shibuya · Tokyo', 35.6595, 139.7005],
    ];

    public function search(string $query): array
    {
        $words = array_filter(preg_split('/[^a-z0-9]+/', Str::lower(Str::ascii($query))) ?: []);
        if ($words === []) {
            return [];
        }

        $scored = [];
        foreach (self::PLACES as [$label, $lat, $lng]) {
            $haystack = Str::lower(Str::ascii($label));
            $hits = count(array_filter($words, fn (string $word) => str_contains($haystack, $word)));
            if ($hits > 0) {
                $scored[] = [$hits, ['label' => $label, 'lat' => $lat, 'lng' => $lng]];
            }
        }

        usort($scored, fn (array $a, array $b) => $b[0] <=> $a[0]);

        return array_slice(array_column($scored, 1), 0, 5);
    }

    public function reverse(Coordinates $coordinates): ?string
    {
        $best = null;
        $bestDistance = 50_000.0;

        foreach (self::PLACES as [$label, $lat, $lng]) {
            $distance = $coordinates->distanceTo(new Coordinates($lat, $lng));
            if ($distance < $bestDistance) {
                [$best, $bestDistance] = [$label, $distance];
            }
        }

        return $best;
    }
}
