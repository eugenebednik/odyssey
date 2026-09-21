<?php

namespace App\Domain;

use InvalidArgumentException;

final readonly class Radius
{
    public const METERS_PER_KM = 1000.0;

    public const METERS_PER_MILE = 1609.344;

    public function __construct(public float $value, public string $unit)
    {
        if (! in_array($unit, ['km', 'mi'], true) || $value <= 0) {
            throw new InvalidArgumentException('Radius must be a positive number of km or mi.');
        }
    }

    public function meters(): int
    {
        return (int) round($this->value * ($this->unit === 'mi' ? self::METERS_PER_MILE : self::METERS_PER_KM));
    }
}
