<?php

namespace App\Integrations\Google;

use App\Contracts\TravelTimeProvider;
use App\Domain\Coordinates;
use App\Exceptions\UpstreamException;
use Illuminate\Http\Client\ConnectionException;
use Illuminate\Http\Client\Factory as Http;

/** Google Routes API — Compute Route Matrix (one origin, many destinations). */
class GoogleRoutes implements TravelTimeProvider
{
    private const ENDPOINT = 'https://routes.googleapis.com/distanceMatrix/v2:computeRouteMatrix';

    private const MODES = ['walk' => 'WALK', 'drive' => 'DRIVE'];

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

    public function matrix(Coordinates $origin, string $mode, array $destinations): array
    {
        if ($destinations === []) {
            return [];
        }

        $ids = array_keys($destinations);
        $waypoint = fn (Coordinates $c) => ['waypoint' => ['location' => ['latLng' => ['latitude' => $c->lat, 'longitude' => $c->lng]]]];

        $body = [
            'origins' => [$waypoint($origin)],
            'destinations' => array_map($waypoint, array_values($destinations)),
            'travelMode' => self::MODES[$mode],
            'languageCode' => $this->language,
        ];
        if ($mode === 'drive') {
            // Typical conditions, the cheapest SKU: live traffic is not worth it for "about 8 min".
            $body['routingPreference'] = 'TRAFFIC_UNAWARE';
        }

        try {
            $response = $this->http
                ->withHeaders($this->auth->headers() + [
                    'X-Goog-FieldMask' => 'originIndex,destinationIndex,duration,distanceMeters,condition',
                ])
                ->timeout($this->timeout)
                ->connectTimeout(5)
                ->asJson()
                ->post(self::ENDPOINT, $body);
        } catch (ConnectionException $e) {
            throw new UpstreamException('routes', 'Connection failed or timed out.', $e);
        }

        if ($response->failed()) {
            throw new UpstreamException('routes', 'HTTP '.$response->status().' '.$response->json('error.status', ''));
        }

        $results = [];
        foreach ((array) $response->json() as $element) {
            $id = $ids[$element['destinationIndex'] ?? -1] ?? null;
            $seconds = (int) rtrim((string) ($element['duration'] ?? ''), 's');

            if ($id === null || ($element['condition'] ?? null) !== 'ROUTE_EXISTS' || $seconds <= 0) {
                continue;
            }

            $results[$id] = [
                'minutes' => max(1, (int) round($seconds / 60)),
                'distanceMeters' => (int) ($element['distanceMeters'] ?? 0),
            ];
        }

        return $results;
    }
}
