<?php

namespace App\Domain;

/**
 * Finds the best round trip: start → every stop once → back to start.
 *
 * "Best" is the least time on the road plus waiting at doors, where arriving
 * somewhere that will be closed costs far more than any detour. Because the trip
 * home is part of the cost, good answers come out as loops rather than
 * out-and-back zig-zags. Stops are few (≤ 8), so an exact depth-first search with
 * pruning is fast and beats any heuristic.
 */
final class RouteOptimizer
{
    /** Minutes of "cost" for a stop that cannot be visited while it is open. */
    public const CLOSED_PENALTY = 10_000;

    /**
     * @param  list<list<int>>  $minutes  travel-time matrix; index 0 is the start/end, 1..n are the stops
     * @param  list<int>  $dwell  minutes spent at each stop (index i-1 belongs to matrix index i)
     * @param  list<list<array{int, int}>|null>  $windows  opening windows per stop as [openMinute, closeMinute]
     *                                                     of the day (close may exceed 1440); null = always open / unknown
     * @return array{order: list<int>, cost: int} order holds stop indexes (0-based)
     */
    public static function bestLoop(array $minutes, array $dwell, array $windows, int $startMinute): array
    {
        $count = count($dwell);
        $best = ['order' => range(0, max(0, $count - 1)), 'cost' => PHP_INT_MAX];

        $search = function (int $at, int $clock, int $cost, array $order, array $left) use (&$search, &$best, $minutes, $dwell, $windows): void {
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
                [$wait, $penalty] = self::doorCost($windows[$stop], $clock + $travel, $dwell[$stop]);

                $remaining = $left;
                unset($remaining[$key]);

                $search(
                    $stop + 1,
                    $clock + $travel + $wait + $dwell[$stop],
                    $cost + $travel + $wait + $penalty,
                    [...$order, $stop],
                    $remaining,
                );
            }
        };

        $search(0, $startMinute, 0, [], range(0, $count - 1));

        return $best;
    }

    /** Cost of a given order, using the same rules as the search (for judging a proposed order). */
    public static function cost(array $order, array $minutes, array $dwell, array $windows, int $startMinute): int
    {
        $at = 0;
        $clock = $startMinute;
        $cost = 0;

        foreach ($order as $stop) {
            $travel = $minutes[$at][$stop + 1];
            [$wait, $penalty] = self::doorCost($windows[$stop], $clock + $travel, $dwell[$stop]);
            $clock += $travel + $wait + $dwell[$stop];
            $cost += $travel + $wait + $penalty;
            $at = $stop + 1;
        }

        return $cost + $minutes[$at][0];
    }

    /**
     * What happens when you show up at $arrival wanting to stay $dwell minutes.
     *
     * @param  list<array{int, int}>|null  $windows
     * @return array{int, int} [minutes waiting for the door to open, penalty]
     */
    public static function doorCost(?array $windows, int $arrival, int $dwell): array
    {
        if ($windows === null) {
            return [0, 0];
        }

        $bestWait = null;
        foreach ($windows as [$open, $close]) {
            $enter = max($arrival, $open);
            // Must get at least half the intended visit in before closing.
            if ($enter + intdiv($dwell, 2) <= $close) {
                $wait = $enter - $arrival;
                $bestWait = $bestWait === null ? $wait : min($bestWait, $wait);
            }
        }

        return $bestWait === null ? [0, self::CLOSED_PENALTY] : [$bestWait, 0];
    }
}
