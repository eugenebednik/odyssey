<?php

namespace App\Integrations\Mock;

use App\Contracts\RoutePlanner;
use App\Contracts\TravelTimeProvider;
use App\Domain\Coordinates;

/**
 * Straight-line estimates. Used for keyless development and as the safety net
 * when the routing API is unavailable — a rough time beats no time.
 */
class EstimatedTravel implements RoutePlanner, TravelTimeProvider
{
    // Streets are never straight: typical detour over the crow-fly distance.
    private const DETOUR = 1.3;

    private const METERS_PER_MINUTE = ['walk' => 80.0, 'drive' => 450.0];

    // Getting to the car, parking.
    private const OVERHEAD_MINUTES = ['walk' => 0, 'drive' => 2];

    public function name(): string
    {
        return 'estimate';
    }

    public function matrix(Coordinates $origin, string $mode, array $destinations): array
    {
        $results = [];
        foreach ($destinations as $id => $destination) {
            $meters = $origin->distanceTo($destination) * self::DETOUR;

            $results[$id] = [
                'minutes' => max(1, (int) round($meters / self::METERS_PER_MINUTE[$mode]) + self::OVERHEAD_MINUTES[$mode]),
                'distanceMeters' => (int) round($meters),
            ];
        }

        return $results;
    }

    public function fullMatrix(array $points, string $mode): array
    {
        $points = array_values($points);
        $matrix = [];

        foreach ($points as $i => $from) {
            $row = $this->matrix($from, $mode, array_map(fn (Coordinates $c) => $c, $points));
            foreach ($points as $j => $to) {
                $matrix[$i][$j] = $i === $j ? ['minutes' => 0, 'distanceMeters' => 0] : $row[$j];
            }
        }

        return $matrix;
    }

    /** Straight segments: there is no road geometry to draw, so no polyline. */
    public function leg(Coordinates $from, Coordinates $to, string $mode): ?array
    {
        // No geometry without a routing service: the clients draw a straight line when the
        // polyline is null, which is honest about what this is.
        return $this->matrix($from, $mode, ['to' => $to])['to'] + ['encodedPolyline' => null];
    }

    public function loop(array $points, string $mode): ?array
    {
        $points = array_values($points);
        $legs = [];

        foreach ($points as $i => $from) {
            $to = $points[($i + 1) % count($points)];
            $legs[] = $this->matrix($from, $mode, ['to' => $to])['to'];
        }

        return ['encodedPolyline' => null, 'legs' => $legs];
    }
}
