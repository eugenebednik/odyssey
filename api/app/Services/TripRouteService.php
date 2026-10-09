<?php

namespace App\Services;

use App\Contracts\RoutePlanner;
use App\Domain\Coordinates;
use App\Exceptions\ApiException;
use App\Models\Trip;
use Carbon\CarbonImmutable;

/**
 * A member's own way to where the group is going.
 *
 * The trip's plan is a loop from whoever made it — their starting point, their order, their
 * geometry. For anyone else it answers the wrong question. This answers the right one: which
 * stop should I be at, and how do I get there from where I am standing?
 *
 * Deciding *which* stop lives here rather than in each client, because three clients each
 * reading a timetable is three chances to disagree about where the group is.
 */
class TripRouteService
{
    public function __construct(private readonly RoutePlanner $routes) {}

    /**
     * @param  'walk'|'drive'  $mode
     * @return array<string, mixed>
     */
    public function toNextStop(Trip $trip, Coordinates $origin, string $mode, CarbonImmutable $localTime, ?int $stopIndex = null): array
    {
        $stops = $this->stops($trip);

        $index = $stopIndex ?? self::nextByClock($stops, $localTime);
        $stop = $stops[$index] ?? null;

        if ($stop === null) {
            throw new ApiException(422, 'validation_failed', 'That stop is not in this trip\'s plan.');
        }

        $leg = $this->routes->leg($origin, new Coordinates((float) $stop['lat'], (float) $stop['lng']), $mode);

        return [
            'stop' => [
                'index' => $index,
                'name' => $stop['name'],
                'lat' => (float) $stop['lat'],
                'lng' => (float) $stop['lng'],
                'arrive' => $stop['arrive'] ?? null,
                'depart' => $stop['depart'] ?? null,
            ],
            'minutes' => $leg['minutes'] ?? self::straightLineMinutes($origin, $stop, $mode),
            'distanceMeters' => $leg['distanceMeters'] ?? self::metresBetween($origin, $stop),
            'encodedPolyline' => $leg['encodedPolyline'] ?? null,
            'estimated' => $leg === null,
        ];
    }

    /**
     * The stop the group is due at now, or the next one they are due at.
     *
     * Past the last departure everyone is still sent to the final stop: the group has not
     * evaporated, and "you have missed everything" helps nobody find them.
     *
     * @param  list<array<string, mixed>>  $stops
     */
    private static function nextByClock(array $stops, CarbonImmutable $localTime): int
    {
        $now = $localTime->format('H:i');

        foreach ($stops as $index => $stop) {
            $depart = is_string($stop['depart'] ?? null) ? $stop['depart'] : null;

            // No timetable at all: the start is the only answer anyone can give.
            if ($depart === null) {
                return $index;
            }

            if ($now < $depart) {
                return $index;
            }
        }

        return max(0, count($stops) - 1);
    }

    /** @return list<array<string, mixed>> */
    private function stops(Trip $trip): array
    {
        $stops = $trip->shared_plan['stops'] ?? null;

        if (! is_array($stops) || $stops === []) {
            throw new ApiException(409, 'no_shared_plan', 'This trip has no plan to go to yet.');
        }

        return array_values($stops);
    }

    /** @param array<string, mixed> $stop */
    private static function metresBetween(Coordinates $origin, array $stop): int
    {
        return (int) round($origin->distanceTo(new Coordinates((float) $stop['lat'], (float) $stop['lng'])));
    }

    /** @param array<string, mixed> $stop */
    private static function straightLineMinutes(Coordinates $origin, array $stop, string $mode): int
    {
        $metres = self::metresBetween($origin, $stop);
        $metresPerMinute = $mode === 'drive' ? 500 : 80;

        return max(1, (int) round($metres / $metresPerMinute));
    }
}
