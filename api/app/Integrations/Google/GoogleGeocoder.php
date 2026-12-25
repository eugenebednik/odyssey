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

    // Most specific first: what a traveller would call "where I am". Below level 2 are blocks and buildings:
    // in Tokyo that is "7-chōme" and "1", which nobody would know as a place.
    private const NEIGHBOURHOOD = ['neighborhood', 'sublocality_level_1', 'sublocality_level_2', 'sublocality'];

    private const BLOCKS = ['sublocality_level_3', 'sublocality_level_4', 'sublocality_level_5'];

    private const CITY = ['locality', 'postal_town', 'administrative_area_level_2', 'administrative_area_level_1'];

    private const REGION = ['administrative_area_level_1', 'country'];

    public function __construct(
        private readonly Http $http,
        private readonly string $apiKey,
        private readonly float $timeout,
        private readonly string $language,
    ) {}

    public function search(string $query): array
    {
        $found = [];
        foreach ($this->call(['address' => $query]) as $result) {
            $lat = $result['geometry']['location']['lat'] ?? null;
            $lng = $result['geometry']['location']['lng'] ?? null;
            if (! is_numeric($lat) || ! is_numeric($lng)) {
                continue;
            }

            $components = $result['address_components'] ?? [];
            $label = $this->label($components) ?? ($result['formatted_address'] ?? 'Unknown place');

            $found[] = [
                'place' => ['label' => $label, 'detail' => $this->detail($components, $label, self::REGION), 'lat' => (float) $lat, 'lng' => (float) $lng],
                // What tells it apart when the region does not: the county, and then the whole address.
                'closer' => [$this->detail($components, $label, ['administrative_area_level_2', ...self::REGION]), $result['formatted_address'] ?? null],
            ];
        }

        return array_slice(self::toldApart($found), 0, 5);
    }

    /**
     * No two results may read the same, or the choice between them is no choice.
     *
     * @param  list<array{place: array{label: string, detail: ?string, lat: float, lng: float}, closer: list<?string>}>  $found
     * @return list<array{label: string, detail: ?string, lat: float, lng: float}>
     */
    private static function toldApart(array $found): array
    {
        $places = array_column($found, 'place');
        $read = fn (array $place) => $place['label']."\n".$place['detail'];

        foreach ([0, 1] as $step) {
            $times = array_count_values(array_map($read, $places));
            foreach ($places as $i => $place) {
                if ($times[$read($place)] > 1) {
                    $places[$i]['detail'] = $found[$i]['closer'][$step] ?? $place['detail'];
                }
            }
        }

        // Still the same words after all that: the same place twice.
        $kept = [];
        foreach ($places as $place) {
            $kept[$read($place)] ??= $place;
        }

        return array_values($kept);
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

    /**
     * The first name of any of these types.
     *
     * @param  list<array<string, mixed>>  $components
     * @param  list<string>  $wanted
     */
    private static function find(array $components, array $wanted): ?string
    {
        foreach ($wanted as $type) {
            foreach ($components as $component) {
                $types = $component['types'] ?? [];
                if (in_array($type, $types, true) && array_intersect(self::BLOCKS, $types) === [] && is_string($component['long_name'] ?? null)) {
                    return $component['long_name'];
                }
            }
        }

        return null;
    }

    /**
     * Where that is, without repeating the label: "Illinois, United States".
     *
     * @param  list<array<string, mixed>>  $components
     * @param  list<string>  $types  smallest first
     */
    private function detail(array $components, string $label, array $types): ?string
    {
        $names = array_map(fn (string $type) => self::find($components, [$type]), $types);
        $names = array_diff(array_unique(array_filter($names)), explode(' · ', $label));

        return $names === [] ? null : implode(', ', $names);
    }

    /** @param list<array<string, mixed>> $components */
    private function label(array $components): ?string
    {
        $area = self::find($components, self::NEIGHBOURHOOD);
        $city = self::find($components, self::CITY);

        return match (true) {
            $area !== null && $city !== null && $area !== $city => "$area · $city",
            $city !== null => $city,
            default => $area,
        };
    }
}
