<?php

namespace App\Integrations\Mock;

use App\Contracts\TravelTimeProvider;
use App\Domain\Coordinates;

/**
 * Straight-line estimates. Used for keyless development and as the safety net
 * when the routing API is unavailable — a rough time beats no time.
 */
class EstimatedTravel implements TravelTimeProvider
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
}
