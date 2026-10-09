<?php

namespace App\Integrations\Google;

use App\Contracts\RoutePlanner;
use App\Contracts\TravelTimeProvider;
use App\Domain\Coordinates;
use App\Exceptions\UpstreamException;
use Illuminate\Http\Client\ConnectionException;
use Illuminate\Http\Client\Factory as Http;

/** Google Routes API — Compute Route Matrix (one origin, many destinations). */
class GoogleRoutes implements RoutePlanner, TravelTimeProvider
{
    private const ENDPOINT = 'https://routes.googleapis.com/distanceMatrix/v2:computeRouteMatrix';

    private const ROUTE_ENDPOINT = 'https://routes.googleapis.com/directions/v2:computeRoutes';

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

    public function fullMatrix(array $points, string $mode): array
    {
        $points = array_values($points);
        $waypoints = array_map(fn (Coordinates $c) => self::waypoint($c), $points);

        $response = $this->send(self::ENDPOINT, 'originIndex,destinationIndex,duration,distanceMeters,condition', [
            'origins' => $waypoints,
            'destinations' => $waypoints,
        ], $mode);

        $size = count($points);
        $matrix = array_fill(0, $size, array_fill(0, $size, null));
        foreach (range(0, $size - 1) as $i) {
            $matrix[$i][$i] = ['minutes' => 0, 'distanceMeters' => 0];
        }

        foreach ((array) $response as $element) {
            $from = $element['originIndex'] ?? null;
            $to = $element['destinationIndex'] ?? null;
            $seconds = (int) rtrim((string) ($element['duration'] ?? ''), 's');

            if (! is_int($from) || ! is_int($to) || $from === $to || ($element['condition'] ?? null) !== 'ROUTE_EXISTS') {
                continue;
            }

            $matrix[$from][$to] = [
                'minutes' => max(1, (int) round($seconds / 60)),
                'distanceMeters' => (int) ($element['distanceMeters'] ?? 0),
            ];
        }

        return $matrix;
    }

    public function leg(Coordinates $from, Coordinates $to, string $mode): ?array
    {
        $response = $this->send(self::ROUTE_ENDPOINT, 'routes.polyline.encodedPolyline,routes.duration,routes.distanceMeters', [
            'origin' => self::waypointLocation($from),
            'destination' => self::waypointLocation($to),
            'polylineQuality' => 'OVERVIEW',
        ], $mode);

        $route = $response['routes'][0] ?? null;
        if (! is_array($route)) {
            return null;
        }

        return [
            'minutes' => max(1, (int) round(((int) rtrim((string) ($route['duration'] ?? '0s'), 's')) / 60)),
            'distanceMeters' => (int) ($route['distanceMeters'] ?? 0),
            'encodedPolyline' => $route['polyline']['encodedPolyline'] ?? null,
        ];
    }

    public function loop(array $points, string $mode): ?array
    {
        $points = array_values($points);
        if (count($points) < 2) {
            return null;
        }

        $start = self::waypointLocation($points[0]);

        $response = $this->send(self::ROUTE_ENDPOINT, 'routes.polyline.encodedPolyline,routes.legs.duration,routes.legs.distanceMeters', [
            'origin' => $start,
            'destination' => $start,
            'intermediates' => array_map(fn (Coordinates $c) => self::waypointLocation($c), array_slice($points, 1)),
            'polylineQuality' => 'OVERVIEW',
        ], $mode);

        $route = $response['routes'][0] ?? null;
        if (! is_array($route)) {
            return null;
        }

        return [
            'encodedPolyline' => $route['polyline']['encodedPolyline'] ?? null,
            'legs' => array_map(fn (array $leg) => [
                'minutes' => max(1, (int) round(((int) rtrim((string) ($leg['duration'] ?? '0s'), 's')) / 60)),
                'distanceMeters' => (int) ($leg['distanceMeters'] ?? 0),
            ], (array) ($route['legs'] ?? [])),
        ];
    }

    /** @return array<string, mixed> */
    private static function waypointLocation(Coordinates $c): array
    {
        return ['location' => ['latLng' => ['latitude' => $c->lat, 'longitude' => $c->lng]]];
    }

    /** @return array<string, mixed> */
    private static function waypoint(Coordinates $c): array
    {
        return ['waypoint' => self::waypointLocation($c)];
    }

    /**
     * @param  array<string, mixed>  $body
     * @return array<int|string, mixed>
     */
    private function send(string $url, string $fieldMask, array $body, string $mode): array
    {
        $body += ['travelMode' => self::MODES[$mode], 'languageCode' => $this->language];
        if ($mode === 'drive') {
            $body['routingPreference'] = 'TRAFFIC_UNAWARE';
        }

        try {
            $response = $this->http
                ->withHeaders($this->auth->headers() + ['X-Goog-FieldMask' => $fieldMask])
                ->timeout($this->timeout)
                ->connectTimeout(5)
                ->asJson()
                ->post($url, $body);
        } catch (ConnectionException $e) {
            throw new UpstreamException('routes', 'Connection failed or timed out.', $e);
        }

        if ($response->failed()) {
            throw new UpstreamException('routes', 'HTTP '.$response->status().' '.$response->json('error.status', ''));
        }

        return (array) $response->json();
    }
}
