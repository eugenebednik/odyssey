<?php

namespace App\Integrations\Mock;

use App\Contracts\ContextProvider;
use App\Domain\Coordinates;

class MockContext implements ContextProvider
{
    // Enough to give the mock gazetteer's cities correct sunset times.
    private const ZONES = [
        [38.72, -9.14, 'Europe/Lisbon'], [41.15, -8.61, 'Europe/Lisbon'], [41.39, 2.17, 'Europe/Madrid'],
        [51.51, -0.13, 'Europe/London'], [48.86, 2.35, 'Europe/Paris'], [52.52, 13.41, 'Europe/Berlin'],
        [41.89, 12.48, 'Europe/Rome'], [52.37, 4.89, 'Europe/Amsterdam'], [40.72, -74.0, 'America/New_York'],
        [37.76, -122.42, 'America/Los_Angeles'], [35.66, 139.70, 'Asia/Tokyo'],
    ];

    public function conditions(Coordinates $coordinates): array
    {
        $zone = null;
        foreach (self::ZONES as [$lat, $lng, $id]) {
            if ($coordinates->distanceTo(new Coordinates($lat, $lng)) < 150_000) {
                $zone = $id;
                break;
            }
        }

        return ['temperatureC' => 22.0, 'condition' => 'Clear', 'timeZone' => $zone];
    }
}
