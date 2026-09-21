<?php

namespace App\Contracts;

use App\Domain\Coordinates;

interface ContextProvider
{
    /**
     * Current conditions at a location.
     *
     * @return array{temperatureC: float|null, condition: string|null, timeZone: string|null}
     */
    public function conditions(Coordinates $coordinates): array;
}
