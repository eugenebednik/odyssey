<?php

namespace App\Domain;

/**
 * Works out whether a venue is open at a given wall-clock time, and which
 * opening windows apply to that calendar day.
 */
final class OpeningHours
{
    private const DAY = 1440;

    private const WEEK = 10_080;

    /**
     * @param  list<array<string, mixed>>|null  $regular  weekly periods
     * @param  list<array<string, mixed>>|null  $current  dated periods for the coming week (holiday-aware)
     */
    public static function evaluate(?array $regular, ?array $current, LocalDateTime $at, int $closingSoonMinutes = 90): HoursResult
    {
        $periods = self::choosePeriods($regular, $current, $at);

        if ($periods === null) {
            return new HoursResult(HoursResult::UNKNOWN, 'Hours unavailable', false, []);
        }

        foreach ($periods as $period) {
            if (isset($period['open']) && ! isset($period['close'])) {
                return new HoursResult(HoursResult::OPEN, 'Always open', true, [['open' => '00:00', 'close' => '24:00']]);
            }
        }

        $windows = self::windowsFor($periods, $at->dayOfWeek());
        $today = array_map(fn (array $w) => [
            'open' => self::format($w[0]),
            'close' => self::formatClose($w[0], $w[1]),
        ], $windows);

        $now = $at->minuteOfDay();

        foreach ($windows as [$start, $end]) {
            if ($now >= $start && $now < $end) {
                $closes = self::format($end > self::DAY ? $end - self::DAY : $end);

                return $end - $now <= $closingSoonMinutes
                    ? new HoursResult(HoursResult::CLOSING_SOON, "Closing soon · $closes", false, $today)
                    : new HoursResult(HoursResult::OPEN, "Open until $closes", false, $today);
            }
        }

        foreach ($windows as [$start]) {
            if ($start > $now) {
                return new HoursResult(HoursResult::CLOSED, 'Opens '.self::format($start), false, $today);
            }
        }

        return new HoursResult(HoursResult::CLOSED, 'Closed for today', false, $today);
    }

    /**
     * Prefer the dated (holiday-aware) periods when they cover the requested date.
     *
     * @return list<array<string, mixed>>|null
     */
    private static function choosePeriods(?array $regular, ?array $current, LocalDateTime $at): ?array
    {
        if ($current !== null) {
            $dates = [];
            foreach ($current as $period) {
                foreach (['open', 'close'] as $edge) {
                    $date = $period[$edge]['date'] ?? null;
                    if (is_array($date) && isset($date['year'], $date['month'], $date['day'])) {
                        $dates[] = $date['year'] * 10_000 + $date['month'] * 100 + $date['day'];
                    }
                }
            }

            $covers = $dates !== [] && $at->dateKey() >= min($dates) && $at->dateKey() <= max($dates);
            if ($covers || $regular === null) {
                return $current;
            }
        }

        return $regular;
    }

    /**
     * Opening windows intersecting the given weekday, as [startMinute, endMinute]
     * relative to that day's midnight. endMinute > 1440 means "closes after midnight".
     *
     * @param  list<array<string, mixed>>  $periods
     * @return list<array{int, int}>
     */
    private static function windowsFor(array $periods, int $dayOfWeek): array
    {
        $dayStart = $dayOfWeek * self::DAY;
        $dayEnd = $dayStart + self::DAY;
        $windows = [];

        foreach ($periods as $period) {
            if (! isset($period['open']['day'], $period['close']['day'])) {
                continue;
            }

            $open = self::minuteOfWeek($period['open']);
            $close = self::minuteOfWeek($period['close']);
            if ($close <= $open) {
                $close += self::WEEK;
            }

            // The week is circular: also look at the period one week earlier/later.
            foreach ([-self::WEEK, 0, self::WEEK] as $shift) {
                $start = $open + $shift;
                $end = $close + $shift;
                if ($start < $dayEnd && $end > $dayStart) {
                    $windows[] = [max($start, $dayStart) - $dayStart, $end - $dayStart];
                }
            }
        }

        usort($windows, fn (array $a, array $b) => $a[0] <=> $b[0]);

        $merged = [];
        foreach ($windows as $window) {
            $last = count($merged) - 1;
            if ($last >= 0 && $window[0] <= $merged[$last][1]) {
                $merged[$last][1] = max($merged[$last][1], $window[1]);
            } else {
                $merged[] = $window;
            }
        }

        return $merged;
    }

    /** @param array<string, mixed> $point */
    private static function minuteOfWeek(array $point): int
    {
        return ((int) $point['day']) * self::DAY + ((int) ($point['hour'] ?? 0)) * 60 + (int) ($point['minute'] ?? 0);
    }

    private static function format(int $minute): string
    {
        return $minute === self::DAY ? '24:00' : sprintf('%02d:%02d', intdiv($minute, 60) % 24, $minute % 60);
    }

    /** A close at or before the open time tells clients "after midnight". */
    private static function formatClose(int $start, int $end): string
    {
        if ($end <= self::DAY) {
            return self::format($end);
        }

        $overflow = $end - self::DAY;

        return $overflow <= $start ? self::format($overflow) : '24:00';
    }
}
