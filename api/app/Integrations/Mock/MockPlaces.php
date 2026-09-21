<?php

namespace App\Integrations\Mock;

use App\Contracts\PlacesProvider;
use App\Domain\Coordinates;
use App\Domain\Place;

/**
 * Deterministic fake venues placed around wherever the user is, so the whole
 * product works locally without a Google key. Data mirrors the design prototype.
 */
class MockPlaces implements PlacesProvider
{
    // [name, kind, types, open, close (24 = always), bearing°, share of radius, rating, ratings, price, about]
    private const VENUES = [
        'cycling' => [
            ['Canal Path Cycles', 'Bike rental', ['bicycle_store'], 9, 19, 300, .18, 4.7, 412, 2, 'City and e-bikes by the hour. Helmets included, no deposit.'],
            ['Riverside Loop', 'Cycle trail · 12 km', ['park'], 0, 24, 135, .30, 4.8, 2290, null, 'Flat, car-free, follows the river past the docks and back.'],
            ['Velo Café', 'Bike hub & coffee', ['cafe'], 8, 18, 20, .45, 4.5, 187, 1, 'Repairs, air, and a good espresso.'],
            ['Old Town Bike Tours', 'Guided tour', ['tour_agency'], 10, 17, 80, .60, 4.9, 655, 3, 'Two-hour guided rides, mostly downhill.'],
        ],
        'museums' => [
            ['City Museum of Art', 'Art museum', ['museum', 'art_gallery'], 10, 18, 35, .22, 4.6, 1832, 2, 'The city collection, from medieval panels to the moderns. Allow 90 minutes.'],
            ['Museum of Design', 'Design & architecture', ['museum'], 11, 20, 280, .35, 4.4, 921, 2, 'Design and architecture, with late opening hours.'],
            ['Maritime Museum', 'History', ['museum'], 10, 17, 120, .55, 4.5, 3104, 2, 'Ship models and the age-of-discovery galleries. Closes early.'],
            ['Natural History', 'Science museum', ['museum'], 9, 17, 205, .75, 4.3, 1477, 1, 'Good with kids, with a planetarium.'],
        ],
        'eating' => [
            ['Market Hall', 'Food hall', ['food_court', 'restaurant'], 8, 20, 10, .12, 4.5, 8421, 2, 'Twelve counters under one roof. Fastest option, no booking.'],
            ['Trattoria Lume', 'Italian · €€', ['italian_restaurant', 'restaurant'], 12, 23, 235, .25, 4.6, 764, 2, 'Kitchen open all afternoon, with a terrace.'],
            ['Bao House', 'Taiwanese · €', ['restaurant'], 11, 22, 60, .40, 4.7, 1290, 1, 'Counter seating, quick. Known for the vegetarian bao.'],
            ['Nordic Kitchen', 'Tasting menu · €€€', ['fine_dining_restaurant', 'restaurant'], 17, 24, 130, .50, 4.8, 388, 4, 'Dinner only. Tasting menu, booking advised.'],
        ],
        'exploring' => [
            ['The Cathedral', 'Landmark', ['church', 'tourist_attraction'], 9, 18, 15, .15, 4.7, 15234, null, 'Climb the tower for the best light over the roofs.'],
            ['Botanical Garden', 'Park', ['park', 'tourist_attraction'], 8, 20, 300, .45, 4.6, 5120, 1, 'Quiet, shaded, and the glasshouse is worth the detour.'],
            ['Observation Deck', 'Viewpoint', ['tourist_attraction'], 10, 22, 110, .65, 4.8, 9870, 2, 'The best view in town, especially towards sunset.'],
            ['Old Harbour Walk', 'Waterfront', ['tourist_attraction'], 0, 24, 170, .80, 4.5, 2210, null, 'Always open. A good way to finish the day.'],
        ],
    ];

    private const KEYWORDS = [
        'cycling' => '/\b(bike|bicycl|cycl)/iu',
        'museums' => '/\b(museum|galler|art\b|histor|exhib)/iu',
        'eating' => '/\b(restaurant|caf|food|eat|bar\b|market|lunch|dinner|breakfast)/iu',
    ];

    public function name(): string
    {
        return 'mock';
    }

    public function searchMany(array $textQueries, Coordinates $center, int $radiusMeters, int $pageSize): array
    {
        return array_merge(...array_map(
            fn (string $query) => $this->search($query, $center, $radiusMeters, $pageSize),
            array_values($textQueries),
        ), ...[[]]);
    }

    /** @return list<Place> */
    private function search(string $textQuery, Coordinates $center, int $radiusMeters, int $pageSize): array
    {
        $set = 'exploring';
        foreach (self::KEYWORDS as $key => $pattern) {
            if (preg_match($pattern, $textQuery)) {
                $set = $key;
                break;
            }
        }

        $places = [];
        foreach (self::VENUES[$set] as [$name, $kind, $types, $open, $close, $bearing, $share, $rating, $count, $price, $about]) {
            $location = self::offset($center, $bearing, $radiusMeters * $share);

            $places[] = new Place(
                id: 'mock-'.preg_replace('/[^a-z0-9]+/', '-', strtolower($name)),
                name: $name,
                location: $location,
                kind: $kind,
                types: $types,
                address: 'Mock Street '.(strlen($name) % 40 + 1),
                rating: $rating,
                ratingCount: $count,
                priceLevel: $price,
                regularPeriods: self::periods($open, $close),
                editorialSummary: $about,
                googleMapsUrl: sprintf('https://www.google.com/maps/search/?api=1&query=%F,%F', $location->lat, $location->lng),
            );
        }

        return array_slice($places, 0, $pageSize);
    }

    /** @return list<array<string, mixed>> */
    private static function periods(int $open, int $close): array
    {
        if ($open === 0 && $close === 24) {
            return [['open' => ['day' => 0, 'hour' => 0, 'minute' => 0]]];
        }

        return array_map(fn (int $day) => [
            'open' => ['day' => $day, 'hour' => $open, 'minute' => 0],
            'close' => $close === 24
                ? ['day' => ($day + 1) % 7, 'hour' => 0, 'minute' => 0]
                : ['day' => $day, 'hour' => $close, 'minute' => 0],
        ], range(0, 6));
    }

    private static function offset(Coordinates $from, float $bearingDegrees, float $meters): Coordinates
    {
        $angular = $meters / 6_371_008.8;
        $bearing = deg2rad($bearingDegrees);
        $lat1 = deg2rad($from->lat);
        $lng1 = deg2rad($from->lng);

        $lat2 = asin(sin($lat1) * cos($angular) + cos($lat1) * sin($angular) * cos($bearing));
        $lng2 = $lng1 + atan2(sin($bearing) * sin($angular) * cos($lat1), cos($angular) - sin($lat1) * sin($lat2));

        return new Coordinates(
            max(-90.0, min(90.0, rad2deg($lat2))),
            fmod(rad2deg($lng2) + 540, 360) - 180,
        );
    }
}
