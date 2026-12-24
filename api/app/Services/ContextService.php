<?php

namespace App\Services;

use App\Contracts\ContextProvider;
use App\Domain\Coordinates;
use App\Domain\LocalDateTime;
use DateTimeImmutable;
use DateTimeZone;

/** Weather + daylight for the idle-screen stat tiles. */
class ContextService
{
    public function __construct(
        private readonly ContextProvider $provider,
        private readonly ResponseCache $cache,
    ) {}

    /** @return array<string, mixed> */
    public function describe(Coordinates $coordinates, LocalDateTime $at): array
    {
        // ~1 km grid: weather does not change street by street.
        $conditions = $this->cache->remember(
            'context',
            ['conditions', $coordinates->rounded(2)->toArray()],
            fn () => $this->provider->conditions($coordinates),
            // An answer without the clock at the place is not kept either: whoever asks again needs it.
            fn (array $value) => $value['temperatureC'] !== null && $value['timeZone'] !== null,
        );

        $celsius = $conditions['temperatureC'];

        return [
            'weather' => $celsius === null ? null : [
                'temperatureC' => $celsius,
                'temperatureF' => round($celsius * 9 / 5 + 32, 1),
                'condition' => $conditions['condition'],
            ],
            'daylight' => self::daylight($coordinates, $at, $conditions['timeZone']),
            'timeZone' => $conditions['timeZone'],
        ];
    }

    /**
     * Sunrise/sunset in the location's wall-clock time. Without a timezone id we
     * fall back to solar time from the longitude, which is within the hour.
     *
     * @return array{sunrise: string, sunset: string, remainingMinutes: int}|null
     */
    public static function daylight(Coordinates $coordinates, LocalDateTime $at, ?string $timeZone): ?array
    {
        $zone = $timeZone !== null
            ? new DateTimeZone($timeZone)
            : new DateTimeZone(sprintf('%+03d:00', max(-12, min(14, (int) round($coordinates->lng / 15)))));

        $noon = new DateTimeImmutable($at->date().' 12:00', $zone);
        $sun = date_sun_info($noon->getTimestamp(), $coordinates->lat, $coordinates->lng);

        // true/false = polar day/night: there is no sunrise or sunset to show.
        if (! is_int($sun['sunrise']) || ! is_int($sun['sunset'])) {
            return null;
        }

        $minuteOfDay = function (int $timestamp) use ($zone): int {
            $local = (new DateTimeImmutable('@'.$timestamp))->setTimezone($zone);

            return (int) $local->format('G') * 60 + (int) $local->format('i');
        };

        $sunrise = $minuteOfDay($sun['sunrise']);
        $sunset = $minuteOfDay($sun['sunset']);
        $now = $at->minuteOfDay();

        return [
            'sunrise' => sprintf('%02d:%02d', intdiv($sunrise, 60), $sunrise % 60),
            'sunset' => sprintf('%02d:%02d', intdiv($sunset, 60), $sunset % 60),
            'remainingMinutes' => max(0, $sunset - max($now, $sunrise)),
        ];
    }
}
