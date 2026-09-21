<?php

namespace App\Domain;

use InvalidArgumentException;

final readonly class Coordinates
{
    private const EARTH_RADIUS_METERS = 6_371_008.8;

    public function __construct(public float $lat, public float $lng)
    {
        if ($lat < -90 || $lat > 90 || $lng < -180 || $lng > 180) {
            throw new InvalidArgumentException('Coordinates out of range.');
        }
    }

    /** Great-circle (haversine) distance in metres. */
    public function distanceTo(self $other): float
    {
        $dLat = deg2rad($other->lat - $this->lat);
        $dLng = deg2rad($other->lng - $this->lng);

        $a = sin($dLat / 2) ** 2
            + cos(deg2rad($this->lat)) * cos(deg2rad($other->lat)) * sin($dLng / 2) ** 2;

        return 2 * self::EARTH_RADIUS_METERS * asin(min(1.0, sqrt($a)));
    }

    public function rounded(int $precision): self
    {
        return new self(round($this->lat, $precision), round($this->lng, $precision));
    }

    /** @return array{lat: float, lng: float} */
    public function toArray(): array
    {
        // 6 decimals ≈ 0.1 m — plenty for a map pin, and keeps payloads tidy.
        return ['lat' => round($this->lat, 6), 'lng' => round($this->lng, 6)];
    }
}
