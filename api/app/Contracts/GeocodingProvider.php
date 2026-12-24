<?php

namespace App\Contracts;

use App\Domain\Coordinates;

interface GeocodingProvider
{
    /**
     * "detail" says which of several places with one name it is: "Illinois, United States".
     *
     * @return list<array{label: string, detail: ?string, lat: float, lng: float}> best match first, at most 5
     */
    public function search(string $query): array;

    /** A short human label ("Alfama · Lisbon") or null when nothing is known. */
    public function reverse(Coordinates $coordinates): ?string;
}
