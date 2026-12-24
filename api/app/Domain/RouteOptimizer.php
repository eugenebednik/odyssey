<?php

namespace App\Domain;

/**
 * Finds the best round trip: start → every stop once → back to start.
 *
 * "Best" is the least time on the road plus waiting at doors plus visiting time
 * lost because a place closes, where arriving somewhere that is about to close costs far
 * more than any detour, and somewhere that is closed far more than that. Lunch and dinner
 * are worth some detour too, to have them at a time people eat and with something else in
 * between. Because the trip home is part of the cost, good answers come out as loops rather
 * than out-and-back zig-zags. Stops are few (≤ 8), so an exact depth-first search with
 * pruning is fast and beats any heuristic.
 */
final class RouteOptimizer
{
    /** Minutes of "cost" for a stop that closes before half the visit is over. */
    public const SHORT_PENALTY = 10_000;

    /**
     * Minutes of "cost" for a stop that is closed. More than eight that are too short: a little of
     * each place is better than a locked door, and nothing else, meals included, may tip that.
     */
    public const CLOSED_PENALTY = 100_000;

    /**
     * Minutes of "cost" for cutting a visit at all, on top of the minutes lost. An order
     * this little longer is better than one that ends a visit early. It is twice the margin
     * DayPlanService allows the model's order, so that margin cannot bring a cut back.
     */
    public const CUT_PENALTY = 10;

    /** Minutes of "cost" for a meal that starts at no time for a meal. */
    public const MEAL_PENALTY = 45;

    /**
     * Nobody eats twice in a row: every minute by which a meal starts sooner than this after the
     * last one costs a minute. Two of them straight after each other cost more than one at an odd time.
     */
    public const MEALS_APART = 180;

    /** Longer than this nobody waits for a better opening while the place is open now. */
    public const MAX_WAIT = 60;

    /** When lunch and dinner start, first and last minute: 11:15–14:30 and 17:30–21:00. */
    private const MEAL_TIMES = [[675, 870], [1050, 1260]];

    /**
     * @param  list<list<int>>  $minutes  travel-time matrix; index 0 is the start/end, 1..n are the stops
     * @param  list<int>  $dwell  minutes spent at each stop (index i-1 belongs to matrix index i)
     * @param  list<list<array{int, int}>|null>  $windows  opening windows per stop as [openMinute, closeMinute]
     *                                                     of the day (close may exceed 1440); null = always open / unknown
     * @param  list<bool>  $meals  whether each stop is for lunch or dinner; none given = none is
     * @return array{order: list<int>, cost: int} order holds stop indexes (0-based)
     */
    public static function bestLoop(array $minutes, array $dwell, array $windows, int $startMinute, array $meals = []): array
    {
        $count = count($dwell);
        $best = ['order' => range(0, max(0, $count - 1)), 'cost' => PHP_INT_MAX];

        $search = function (int $at, int $clock, int $cost, array $order, array $left, ?int $ate) use (&$search, &$best, $minutes, $dwell, $windows, $meals): void {
            if ($cost >= $best['cost']) {
                return; // already worse than a complete loop we know
            }

            if ($left === []) {
                $total = $cost + $minutes[$at][0];
                if ($total < $best['cost']) {
                    $best = ['order' => $order, 'cost' => $total];
                }

                return;
            }

            foreach ($left as $key => $stop) {
                $travel = $minutes[$at][$stop + 1];
                $visit = self::visit($windows[$stop], $clock + $travel, $dwell[$stop]);
                $meal = $meals[$stop] ?? false;
                $leaves = $clock + $travel + $visit['wait'] + $visit['stay'];

                $remaining = $left;
                unset($remaining[$key]);

                $search(
                    $stop + 1,
                    $leaves,
                    $cost + $travel + self::visitCost($visit, $clock + $travel, $dwell[$stop], $meal, $ate),
                    [...$order, $stop],
                    $remaining,
                    $meal ? $leaves : $ate,
                );
            }
        };

        $search(0, $startMinute, 0, [], range(0, $count - 1), null);

        return $best;
    }

    /** Cost of a given order, using the same rules as the search (for judging a proposed order). */
    public static function cost(array $order, array $minutes, array $dwell, array $windows, int $startMinute, array $meals = []): int
    {
        $at = 0;
        $clock = $startMinute;
        $cost = 0;
        $ate = null;

        foreach ($order as $stop) {
            $travel = $minutes[$at][$stop + 1];
            $visit = self::visit($windows[$stop], $clock + $travel, $dwell[$stop]);
            $meal = $meals[$stop] ?? false;
            $cost += $travel + self::visitCost($visit, $clock + $travel, $dwell[$stop], $meal, $ate);
            $clock += $travel + $visit['wait'] + $visit['stay'];
            $ate = $meal ? $clock : $ate;
            $at = $stop + 1;
        }

        return $cost + $minutes[$at][0];
    }

    /**
     * What happens when you show up at $arrival wanting to stay $dwell minutes: wait for
     * the door if it is still shut, and leave when the place closes. "closesAt" is the
     * closing minute that cut the stay short, null when nothing did.
     *
     * An opening that leaves room for at least half the visit is taken first, even if that
     * means waiting for it: but not for hours (MAX_WAIT) while the place is open until then. Lunch
     * that closes at two is a short lunch, not a dinner at six. One with less than the shortest
     * visit left in it (DayAdvice::MIN_DWELL) is no lunch at all, and counts only where there is no
     * other. Whatever is left is still true: see tooShort(). "closed" is only for a door that is
     * shut and does not open again.
     *
     * @param  list<array{int, int}>|null  $windows
     * @return array{wait: int, stay: int, closed: bool, closesAt: int|null}
     */
    public static function visit(?array $windows, int $arrival, int $dwell): array
    {
        // The first opening of each sort: with room for half the visit, for some of it, for hardly any.
        [$half, $some, $scrap] = [null, null, null];
        foreach ($windows ?? [] as [$open, $close]) {
            $enter = max($arrival, $open);
            $stay = min($dwell, $close - $enter);
            if ($stay <= 0) {
                continue;
            }

            $visit = ['wait' => $enter - $arrival, 'stay' => $stay, 'closed' => false, 'closesAt' => $stay < $dwell ? $close : null];
            if (! self::tooShort($visit, $dwell)) {
                $half = $half === null || $visit['wait'] < $half['wait'] ? $visit : $half;
            } elseif ($stay >= DayAdvice::MIN_DWELL) {
                $some = $some === null || $visit['wait'] < $some['wait'] ? $visit : $some;
            } else {
                $scrap = $scrap === null || $visit['wait'] < $scrap['wait'] ? $visit : $scrap;
            }
        }

        if ($half !== null && $some !== null && $half['wait'] > $some['wait'] + self::MAX_WAIT) {
            return $some;
        }

        // No hours at all means unknown or always open; hours that are over mean closed.
        return $half ?? $some ?? $scrap ?? ['wait' => 0, 'stay' => $dwell, 'closed' => $windows !== null, 'closesAt' => null];
    }

    /**
     * Less than half of the intended visit is left before the place closes.
     *
     * @param  array{wait: int, stay: int, closed: bool, closesAt: int|null}  $visit
     */
    public static function tooShort(array $visit, int $dwell): bool
    {
        return $dwell > $visit['stay'] * 2;
    }

    /**
     * @param  array{wait: int, stay: int, closed: bool, closesAt: int|null}  $visit
     * @param  int|null  $ate  when the meal before this one was over
     */
    private static function visitCost(array $visit, int $arrival, int $dwell, bool $meal, ?int $ate): int
    {
        $lost = $visit['closed'] ? $dwell : $dwell - $visit['stay'];
        $enters = $arrival + $visit['wait'];

        $bad = match (true) {
            $visit['closed'] => self::CLOSED_PENALTY,
            self::tooShort($visit, $dwell) => self::SHORT_PENALTY,
            default => 0,
        };

        return $visit['wait'] + $bad
            + ($lost > 0 ? self::CUT_PENALTY + $lost : 0)
            + ($meal && ($visit['closed'] || ! self::isMealTime($enters)) ? self::MEAL_PENALTY : 0)
            + ($meal && $ate !== null ? max(0, self::MEALS_APART - ($enters - $ate)) : 0);
    }

    private static function isMealTime(int $minute): bool
    {
        foreach (self::MEAL_TIMES as [$first, $last]) {
            if ($minute % 1440 >= $first && $minute % 1440 <= $last) {
                return true;
            }
        }

        return false;
    }
}
