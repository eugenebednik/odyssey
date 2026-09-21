<?php

namespace App\Contracts;

use App\Domain\Coordinates;

interface GeocodingProvider
{
    /** @return list<array{label: string, lat: float, lng: float}> best match first, at most 5 */
    public function search(string $query): array;

    /** A short human label ("Alfama · Lisbon") or null when nothing is known. */
    public function reverse(Coordinates $coordinates): ?string;
}
