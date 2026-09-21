<?php

namespace App\Integrations\Google;

use App\Contracts\PlacesProvider;
use App\Domain\Coordinates;
use App\Domain\Place;
use App\Exceptions\UpstreamException;
use Illuminate\Http\Client\Factory as Http;
use Illuminate\Http\Client\Pool;
use Illuminate\Http\Client\Response;
use Illuminate\Support\Facades\Log;

/** Google Places API (New) — Text Search. */
class GooglePlaces implements PlacesProvider
{
    private const ENDPOINT = 'https://places.googleapis.com/v1/places:searchText';

    // Only what the app renders — the field mask also decides the billing SKU.
    private const FIELDS = [
        'places.id', 'places.displayName', 'places.primaryTypeDisplayName', 'places.types',
        'places.formattedAddress', 'places.location', 'places.rating', 'places.userRatingCount',
        'places.priceLevel', 'places.regularOpeningHours.periods', 'places.currentOpeningHours.periods',
        'places.editorialSummary', 'places.googleMapsUri', 'places.websiteUri', 'places.businessStatus',
    ];

    private const PRICE_LEVELS = [
        'PRICE_LEVEL_FREE' => 0, 'PRICE_LEVEL_INEXPENSIVE' => 1, 'PRICE_LEVEL_MODERATE' => 2,
        'PRICE_LEVEL_EXPENSIVE' => 3, 'PRICE_LEVEL_VERY_EXPENSIVE' => 4,
    ];

    private readonly GoogleAuth $auth;

    public function __construct(
        private readonly Http $http,
        GoogleAuth|string $auth,
        private readonly float $timeout,
        private readonly string $language,
    ) {
        $this->auth = is_string($auth) ? GoogleAuth::withApiKey($auth) : $auth;
    }

    public function name(): string
    {
        return 'google';
    }

    public function searchMany(array $textQueries, Coordinates $center, int $radiusMeters, int $pageSize): array
    {
        $textQueries = array_values($textQueries);
        if ($textQueries === []) {
            return [];
        }

        // Resolved once, outside the pool: a service account may need a token exchange first.
        $headers = $this->auth->headers() + ['X-Goog-FieldMask' => implode(',', self::FIELDS)];

        $responses = $this->http->pool(fn (Pool $pool) => array_map(
            fn (string $query) => $pool
                ->withHeaders($headers)
                ->timeout($this->timeout)
                ->connectTimeout(5)
                ->asJson()
                ->post(self::ENDPOINT, [
                    'textQuery' => $query,
                    'pageSize' => max(1, min(20, $pageSize)),
                    'languageCode' => $this->language,
                    'locationBias' => ['circle' => [
                        'center' => ['latitude' => $center->lat, 'longitude' => $center->lng],
                        'radius' => (float) min(50_000, $radiusMeters),
                    ]],
                ]),
            $textQueries,
        ));

        $places = [];
        $failures = [];

        foreach ($responses as $response) {
            if (! $response instanceof Response) {
                $failures[] = 'connection failed or timed out';

                continue;
            }

            if ($response->failed()) {
                $failures[] = 'HTTP '.$response->status().' '.$response->json('error.status', '');

                continue;
            }

            foreach ((array) $response->json('places', []) as $raw) {
                $place = $this->map($raw);
                if ($place !== null) {
                    $places[] = $place;
                }
            }
        }

        if (count($failures) === count($textQueries)) {
            throw new UpstreamException('places', 'All searches failed: '.$failures[0]);
        }

        if ($failures !== []) {
            Log::warning('Some place searches failed.', ['failed' => count($failures), 'of' => count($textQueries)]);
        }

        return $places;
    }

    /** @param array<string, mixed> $raw */
    private function map(array $raw): ?Place
    {
        $lat = $raw['location']['latitude'] ?? null;
        $lng = $raw['location']['longitude'] ?? null;
        $name = $raw['displayName']['text'] ?? null;

        if (! isset($raw['id']) || ! is_numeric($lat) || ! is_numeric($lng) || ! is_string($name)) {
            return null;
        }

        if (($raw['businessStatus'] ?? 'OPERATIONAL') !== 'OPERATIONAL') {
            return null; // permanently or temporarily closed businesses are noise
        }

        return new Place(
            id: (string) $raw['id'],
            name: $name,
            location: new Coordinates((float) $lat, (float) $lng),
            kind: $raw['primaryTypeDisplayName']['text'] ?? null,
            types: array_values(array_filter((array) ($raw['types'] ?? []), 'is_string')),
            address: $raw['formattedAddress'] ?? null,
            rating: isset($raw['rating']) ? (float) $raw['rating'] : null,
            ratingCount: isset($raw['userRatingCount']) ? (int) $raw['userRatingCount'] : null,
            priceLevel: self::PRICE_LEVELS[$raw['priceLevel'] ?? ''] ?? null,
            regularPeriods: $raw['regularOpeningHours']['periods'] ?? null,
            currentPeriods: $raw['currentOpeningHours']['periods'] ?? null,
            editorialSummary: $raw['editorialSummary']['text'] ?? null,
            googleMapsUrl: $raw['googleMapsUri'] ?? null,
            websiteUrl: $raw['websiteUri'] ?? null,
        );
    }
}
