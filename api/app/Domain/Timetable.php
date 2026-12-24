<?php

namespace App\Domain;

/**
 * The times of a day's stops as minutes after midnight of its own date.
 *
 * A timetable is clock times only, so one that goes past midnight starts again at 00:00 halfway. Read as
 * minutes that keep climbing, 00:23 comes after 23:41 and not before it. They climb from the time the day
 * starts at, if it says so: one that sets off at 23:50 has its very first stop on the next morning.
 */
final class Timetable
{
    /** Minutes in a day. */
    public const DAY = 1440;

    /**
     * @param  array<string, mixed>  $plan  as a trip keeps it
     * @return list<array{arrive: ?int, depart: ?int}> one per stop; null where the plan has no time
     */
    public static function of(array $plan): array
    {
        $last = self::minuteOf($plan['startTime'] ?? null) ?? 0;

        $climb = function (mixed $clock) use (&$last): ?int {
            $minute = self::minuteOf($clock);
            while ($minute !== null && $minute < $last) {
                $minute += self::DAY;
            }
            $last = $minute ?? $last;

            return $minute;
        };

        return array_map(
            fn (array $stop) => ['arrive' => $climb($stop['arrive'] ?? null), 'depart' => $climb($stop['depart'] ?? null)],
            array_values($plan['stops'] ?? []),
        );
    }

    /**
     * When the last stop is over; 0 for a day without any times.
     *
     * @param  array<string, mixed>  $plan
     */
    public static function end(array $plan): int
    {
        return max(0, ...array_map(fn (array $stop) => $stop['depart'] ?? $stop['arrive'] ?? 0, self::of($plan)));
    }

    public static function minuteOf(mixed $clock): ?int
    {
        return is_string($clock) ? (int) substr($clock, 0, 2) * 60 + (int) substr($clock, 3, 2) : null;
    }
}
