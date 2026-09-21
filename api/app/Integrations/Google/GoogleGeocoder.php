<?php

namespace App\Integrations\Google;

use App\Contracts\GeocodingProvider;
use App\Domain\Coordinates;
use App\Exceptions\UpstreamException;
use Illuminate\Http\Client\ConnectionException;
use Illuminate\Http\Client\Factory as Http;

/**
 * Google Geocoding API. This API only accepts the key as a query parameter, so
 * exceptions raised here must never include the request URL.
 */
class GoogleGeocoder implements GeocodingProvider
{
    private const ENDPOINT = 'https://maps.googleapis.com/maps/api/geocode/json';

    // Most specific first: what a traveller would call "where I am".
    private const NEIGHBOURHOOD = ['neighborhood', 'sublocality_level_1', 'sublocality'];

    private const CITY = ['locality', 'postal_town', 'administrative_area_level_2', 'administrative_area_level_1'];

    public function __construct(
        private readonly Http $http,
        private readonly string $apiKey,
        private readonly float $timeout,
        private readonly string $language,
    ) {}

    public function search(string $query): array
    {
        $results = $this->call(['address' => $query]);

        return array_slice(array_values(array_filter(array_map(function (array $result): ?array {
            $lat = $result['geometry']['location']['lat'] ?? null;
            $lng = $result['geometry']['location']['lng'] ?? null;
            if (! is_numeric($lat) || ! is_numeric($lng)) {
                return null;
            }

            return [
                'label' => $this->label($result['address_components'] ?? []) ?? ($result['formatted_address'] ?? 'Unknown place'),
                'lat' => (float) $lat,
                'lng' => (float) $lng,
            ];
        }, $results))), 0, 5);
    }

    public function reverse(Coordinates $coordinates): ?string
    {
        $results = $this->call(['latlng' => $coordinates->lat.','.$coordinates->lng]);

        // Components differ per result; merge the first few to find both parts.
        $components = [];
        foreach (array_slice($results, 0, 4) as $result) {
            $components = array_merge($components, $result['address_components'] ?? []);
        }

        return $this->label($components) ?? ($results[0]['formatted_address'] ?? null);
    }

    /**
     * @param  array<string, string>  $params
     * @return list<array<string, mixed>>
     */
    private function call(array $params): array
    {
        try {
            $response = $this->http
                ->timeout($this->timeout)
                ->connectTimeout(5)
                ->get(self::ENDPOINT, $params + ['key' => $this->apiKey, 'language' => $this->language]);
        } catch (ConnectionException) {
            // Deliberately not chaining the original exception: its message holds the URL + key.
            throw new UpstreamException('geocoding', 'Connection failed or timed out.');
        }

        $status = $response->json('status');

        if ($response->failed() || ! in_array($status, ['OK', 'ZERO_RESULTS'], true)) {
            throw new UpstreamException('geocoding', 'HTTP '.$response->status().' status '.($status ?? 'none'));
        }

        return (array) $response->json('results', []);
    }

    /** @param list<array<string, mixed>> $components */
    private function label(array $components): ?string
    {
        $find = function (array $wanted) use ($components): ?string {
            foreach ($wanted as $type) {
                foreach ($components as $component) {
                    if (in_array($type, $component['types'] ?? [], true) && is_string($component['long_name'] ?? null)) {
                        return $component['long_name'];
                    }
                }
            }

            return null;
        };

        $area = $find(self::NEIGHBOURHOOD);
        $city = $find(self::CITY);

        return match (true) {
            $area !== null && $city !== null && $area !== $city => "$area · $city",
            $city !== null => $city,
            default => $area,
        };
    }
}
