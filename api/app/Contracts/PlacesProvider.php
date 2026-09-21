<?php

namespace App\Contracts;

use App\Domain\Coordinates;
use App\Domain\Place;

interface PlacesProvider
{
    public function name(): string;

    /**
     * Run several text searches (concurrently where possible), biased to the circle.
     * Individual searches may fail as long as one succeeds; duplicates are allowed.
     *
     * @param  list<string>  $textQueries
     * @return list<Place>
     */
    public function searchMany(array $textQueries, Coordinates $center, int $radiusMeters, int $pageSize): array;
}
