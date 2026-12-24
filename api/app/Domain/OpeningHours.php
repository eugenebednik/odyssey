<?php

namespace App\Domain;

/**
 * Works out whether a venue is open at a given wall-clock time, and which
 * opening windows apply to that calendar day, to the days after it and to an
 * ordinary week.
 *
 * Google gives two sets of periods: the weekly ones, and dated ones for the seven days
 * from the moment it was asked, holidays applied. Dated ones win where they apply.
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
        $windows = self::windowsOn($at->dayNumber(), $regular, $current, $at->dayNumber());

        if ($windows === null) {
            return new HoursResult(HoursResult::UNKNOWN, 'Hours unavailable', false, []);
        }

        $today = self::written($windows);

        $allDay = [['open' => '00:00', 'close' => '24:00']];
        if ($today === $allDay && (self::neverCloses($regular) || self::neverCloses($current))) {
            // A place that never shuts can still be shut for Christmas. "Always" is said of all the
            // days that are asked about next, so it has to be true of each of them.
            if (array_filter(self::week($regular, $current, $at), fn (array $day) => $day['windows'] !== $allDay) === []) {
                return new HoursResult(HoursResult::OPEN, 'Always open', true, $today);
            }
        }

        $now = $at->minuteOfDay();

        foreach ($windows as [$start, $end]) {
            if ($now >= $start && $now < $end) {
                // Midnight is not the end where the next date begins open.
                $next = $end === self::DAY ? self::windowsOn($at->dayNumber() + 1, $regular, $current, $at->dayNumber())[0] ?? null : null;
                if ($next !== null && $next[0] === 0) {
                    $end += $next[1];
                }
                if ($end >= 2 * self::DAY) {
                    return new HoursResult(HoursResult::OPEN, 'Open past midnight', false, $today);
                }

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
     * The opening windows of seven dates, from the asked one on. Null when the hours are unknown.
     *
     * @param  list<array<string, mixed>>|null  $regular
     * @param  list<array<string, mixed>>|null  $current
     * @return list<array{date: string, windows: list<array{open: string, close: string}>}>|null
     */
    public static function week(?array $regular, ?array $current, LocalDateTime $at): ?array
    {
        if ($regular === null && $current === null) {
            return null;
        }

        $asked = $at->dayNumber();

        return array_map(fn (int $day) => [
            'date' => gmdate('Y-m-d', $day * 86_400),
            'windows' => self::written(self::windowsOn($day, $regular, $current, $asked) ?? []),
        ], range($asked, $asked + 6));
    }

    /**
     * The opening windows of an ordinary week, Monday (1) to Sunday (7). Null when unknown.
     *
     * @param  list<array<string, mixed>>|null  $regular
     * @return list<array{weekday: int, windows: list<array{open: string, close: string}>}>|null
     */
    public static function usual(?array $regular): ?array
    {
        return $regular === null ? null : array_map(fn (int $weekday) => [
            'weekday' => $weekday,
            'windows' => self::written(self::weekly($regular, $weekday % 7)),
        ], range(1, 7));
    }

    /**
     * Opening windows of one date, as [startMinute, endMinute] relative to its midnight.
     * endMinute > 1440 means "closes after midnight".
     *
     * @param  int  $day  see LocalDateTime::dayNumber()
     * @param  int  $asked  the date the visitor asked about
     * @return list<array{int, int}>|null null = unknown
     */
    private static function windowsOn(int $day, ?array $regular, ?array $current, int $asked): ?array
    {
        $weekday = (($day + 4) % 7 + 7) % 7; // 1970-01-01 was a Thursday
        $usual = $regular === null ? null : self::weekly($regular, $weekday);
        $from = self::datedFrom($current ?? [], $asked);

        if ($from !== null && $day >= $from && $day < $from + 7) {
            return self::dated($current, $day, $usual ?? []);
        }

        return $usual ?? ($current === null ? null : self::weekly($current, $weekday));
    }

    /**
     * The first of the seven dates the dated periods are about.
     *
     * Google does not say which day that is, and a day without a period is a day the place is
     * shut. So a museum shut for Christmas has no period on the 25th, and reading the dates that
     * are there as the whole range would call it open. What is known is that all of them lie
     * within seven days, and that nobody asks about a day that has passed.
     *
     * @param  list<array<string, mixed>>  $current
     */
    private static function datedFrom(array $current, int $asked): ?int
    {
        $days = [];
        foreach ($current as $period) {
            $days[] = self::dayOf($period['open'] ?? []);
            // Any other close may be the morning after the last day.
            $days[] = ($period['close']['truncated'] ?? false) ? self::dayOf($period['close']) : null;
        }
        $days = array_filter($days, fn (?int $day) => $day !== null);

        return $days === [] ? null : max(max($days) - 6, min(min($days), $asked));
    }

    /**
     * @param  list<array<string, mixed>>  $current
     * @param  list<array{int, int}>  $usual  the ordinary windows of that weekday
     * @return list<array{int, int}>
     */
    private static function dated(array $current, int $day, array $usual): array
    {
        $windows = [];

        foreach ($current as $period) {
            $openDay = self::dayOf($period['open'] ?? []);
            if ($openDay === null) {
                continue;
            }

            $open = ($openDay - $day) * self::DAY + self::minuteOfDay($period['open']);
            $closeDay = self::dayOf($period['close'] ?? []);
            $close = $closeDay === null ? $open + self::WEEK : ($closeDay - $day) * self::DAY + self::minuteOfDay($period['close']);

            // Google cuts the last evening off at 23:59. The place goes on past midnight, until
            // its ordinary closing time as far as anybody knows.
            if ($period['close']['truncated'] ?? false) {
                $close++;
                foreach ($usual as [$start, $end]) {
                    if ($close === self::DAY && $start === $open) {
                        $close = max($close, $end);
                    }
                }
            }

            if ($open < self::DAY && $close > 0) {
                $windows[] = [max(0, $open), $close];
            }
        }

        return self::merged($windows);
    }

    /**
     * @param  list<array<string, mixed>>  $periods
     * @param  int  $weekday  0 = Sunday … 6 = Saturday
     * @return list<array{int, int}>
     */
    private static function weekly(array $periods, int $weekday): array
    {
        $dayStart = $weekday * self::DAY;
        $windows = [];

        foreach ($periods as $period) {
            if (isset($period['open']) && ! isset($period['close'])) {
                return [[0, self::DAY]]; // around the clock
            }
            if (! isset($period['open']['day'], $period['close']['day'])) {
                continue;
            }

            $open = ((int) $period['open']['day']) * self::DAY + self::minuteOfDay($period['open']);
            $close = ((int) $period['close']['day']) * self::DAY + self::minuteOfDay($period['close']);
            if ($close <= $open) {
                $close += self::WEEK;
            }

            // The week is circular: also look at the period one week earlier/later.
            foreach ([-self::WEEK, 0, self::WEEK] as $shift) {
                $start = $open + $shift - $dayStart;
                $end = $close + $shift - $dayStart;
                if ($start < self::DAY && $end > 0) {
                    $windows[] = [max(0, $start), $end];
                }
            }
        }

        return self::merged($windows);
    }

    /**
     * @param  list<array{int, int}>  $windows
     * @return list<array{int, int}> in order, with those that touch joined
     */
    private static function merged(array $windows): array
    {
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

    /**
     * A place that never shuts has no close in its weekly periods. The dated ones cut it off at
     * both ends of the seven days instead.
     *
     * @param  list<array<string, mixed>>|null  $periods
     */
    private static function neverCloses(?array $periods): bool
    {
        foreach ($periods ?? [] as $period) {
            if (isset($period['open']) && (! isset($period['close'])
                || (($period['open']['truncated'] ?? false) && ($period['close']['truncated'] ?? false)))) {
                return true;
            }
        }

        return false;
    }

    /** @param array<string, mixed> $point */
    private static function dayOf(array $point): ?int
    {
        $date = $point['date'] ?? null;

        return is_array($date) && isset($date['year'], $date['month'], $date['day'])
            ? (int) floor(gmmktime(12, 0, 0, (int) $date['month'], (int) $date['day'], (int) $date['year']) / 86_400)
            : null;
    }

    /** @param array<string, mixed> $point */
    private static function minuteOfDay(array $point): int
    {
        return ((int) ($point['hour'] ?? 0)) * 60 + (int) ($point['minute'] ?? 0);
    }

    /**
     * @param  list<array{int, int}>  $windows
     * @return list<array{open: string, close: string}>
     */
    private static function written(array $windows): array
    {
        return array_map(fn (array $window) => [
            'open' => self::format($window[0]),
            'close' => self::formatClose($window[0], $window[1]),
        ], $windows);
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
