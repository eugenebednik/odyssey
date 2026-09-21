<?php

namespace App\Contracts;

use App\Domain\Coordinates;

interface TravelTimeProvider
{
    public function name(): string;

    /**
     * Travel time from one origin to many destinations.
     *
     * @param  'walk'|'drive'  $mode
     * @param  array<string, Coordinates>  $destinations  keyed by venue id
     * @return array<string, array{minutes: int, distanceMeters: int}> keyed by venue id; unreachable ids are omitted
     */
    public function matrix(Coordinates $origin, string $mode, array $destinations): array;
}
