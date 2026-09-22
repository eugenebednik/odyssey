<?php

namespace App\Contracts;

use App\Domain\Coordinates;

interface RoutePlanner
{
    public function name(): string;

    /**
     * Travel between every pair of points.
     *
     * @param  list<Coordinates>  $points
     * @param  'walk'|'drive'  $mode
     * @return list<list<array{minutes: int, distanceMeters: int}|null>> [from][to]; null = no route
     */
    public function fullMatrix(array $points, string $mode): array;

    /**
     * One continuous route through the points in order, returning to the first.
     *
     * @param  list<Coordinates>  $points  start first, then the stops in visiting order
     * @param  'walk'|'drive'  $mode
     * @return array{encodedPolyline: ?string, legs: list<array{minutes: int, distanceMeters: int}>}|null
     */
    public function loop(array $points, string $mode): ?array;
}
