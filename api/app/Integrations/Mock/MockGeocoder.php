<?php

namespace App\Integrations\Mock;

use App\Contracts\GeocodingProvider;
use App\Domain\Coordinates;
use Illuminate\Support\Str;

/** A tiny gazetteer for keyless local development. */
class MockGeocoder implements GeocodingProvider
{
    private const PLACES = [
        ['Alfama · Lisbon', 'Portugal', 38.7118, -9.1300],
        ['Ribeira · Porto', 'Portugal', 41.1407, -8.6110],
        ['Gràcia · Barcelona', 'Catalonia, Spain', 41.4036, 2.1560],
        ['Soho · London', 'England, United Kingdom', 51.5136, -0.1365],
        ['Le Marais · Paris', 'Île-de-France, France', 48.8590, 2.3622],
        ['Mitte · Berlin', 'Germany', 52.5200, 13.4050],
        ['Trastevere · Rome', 'Lazio, Italy', 41.8896, 12.4700],
        ['Jordaan · Amsterdam', 'North Holland, Netherlands', 52.3740, 4.8830],
        ['SoHo · New York', 'United States', 40.7233, -74.0030],
        ['Mission District · San Francisco', 'California, United States', 37.7599, -122.4148],
        ['Shibuya · Tokyo', 'Japan', 35.6595, 139.7005],
        // One name, several places: the search has to ask which.
        ['Springfield', 'Illinois, United States', 39.7817, -89.6501],
        ['Springfield', 'Missouri, United States', 37.2090, -93.2923],
        ['Springfield', 'Massachusetts, United States', 42.1015, -72.5898],
    ];

    public function search(string $query): array
    {
        $words = array_filter(preg_split('/[^a-z0-9]+/', Str::lower(Str::ascii($query))) ?: []);
        if ($words === []) {
            return [];
        }

        $scored = [];
        foreach (self::PLACES as [$label, $detail, $lat, $lng]) {
            $haystack = Str::lower(Str::ascii($label.' '.$detail));
            $hits = count(array_filter($words, fn (string $word) => str_contains($haystack, $word)));
            if ($hits > 0) {
                $scored[] = [$hits, ['label' => $label, 'detail' => $detail, 'lat' => $lat, 'lng' => $lng]];
            }
        }

        // Only the best matches: "Lisbon, Portugal" is one place, not that one and Porto.
        $most = max([0, ...array_column($scored, 0)]);

        return array_slice(array_column(array_filter($scored, fn (array $match) => $match[0] === $most), 1), 0, 5);
    }

    public function reverse(Coordinates $coordinates): ?string
    {
        $best = null;
        $bestDistance = 50_000.0;

        foreach (self::PLACES as [$label, , $lat, $lng]) {
            $distance = $coordinates->distanceTo(new Coordinates($lat, $lng));
            if ($distance < $bestDistance) {
                [$best, $bestDistance] = [$label, $distance];
            }
        }

        return $best;
    }
}
