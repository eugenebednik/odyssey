<?php

use App\Domain\DayAdvice;
use App\Domain\RouteOptimizer;

/** Symmetric matrix from points on a plane, 1 unit = 1 minute. Index 0 is home. */
function planeMatrix(array $points): array
{
    return array_map(fn ($a) => array_map(fn ($b) => (int) round(hypot($a[0] - $b[0], $a[1] - $b[1])), $points), $points);
}

it('walks a loop instead of zig-zagging', function () {
    // Home in the middle of the bottom edge; four stops on the corners of a square.
    $matrix = planeMatrix([[50, 0], [0, 10], [100, 10], [100, 90], [0, 90]]);

    $best = RouteOptimizer::bestLoop($matrix, [30, 30, 30, 30], [null, null, null, null], 600);

    // Either direction around the square is optimal; crossing the diagonal is not.
    expect($best['order'])->toBeIn([[0, 3, 2, 1], [1, 2, 3, 0]])
        ->and($best['cost'])->toBe(RouteOptimizer::cost($best['order'], $matrix, [30, 30, 30, 30], [null, null, null, null], 600))
        ->and($best['cost'])->toBeLessThan(RouteOptimizer::cost([0, 2, 1, 3], $matrix, [30, 30, 30, 30], [null, null, null, null], 600));
});

it('counts the trip home, so the last stop is the one nearest the start', function () {
    $matrix = planeMatrix([[0, 0], [10, 0], [60, 0]]);

    expect(RouteOptimizer::bestLoop($matrix, [20, 20], [null, null], 600)['cost'])->toBe(120);
});

it('visits a place before it closes even when that is a detour', function () {
    // Stop 0 is near; stop 1 is 40 min away and closes at 11:40 — reachable only if visited first.
    $matrix = planeMatrix([[0, 0], [10, 0], [40, 0]]);
    $windows = [null, [[540, 700]]];

    expect(RouteOptimizer::bestLoop($matrix, [60, 30], $windows, 600)['order'])->toBe([1, 0]);
});

it('prefers doing something else over waiting at a closed door', function () {
    $matrix = planeMatrix([[0, 0], [5, 0], [5, 5]]);
    $windows = [[[720, 1200]], null]; // stop 0 opens at noon

    expect(RouteOptimizer::bestLoop($matrix, [30, 90], $windows, 600)['order'])->toBe([1, 0]);
});

it('uses a later window of a split shift', function () {
    $stay = fn (?array $windows, int $arrival) => RouteOptimizer::visit($windows, $arrival, 60);
    $whole = ['wait' => 0, 'stay' => 60, 'closed' => false, 'closesAt' => null];

    expect($stay([[720, 900], [1140, 1380]], 960))->toBe([...$whole, 'wait' => 180])
        ->and($stay([[720, 900]], 960))->toBe([...$whole, 'closed' => true])
        ->and($stay([], 960))->toBe([...$whole, 'closed' => true])         // closed all day
        ->and($stay([[1080, 1560]], 1430))->toBe($whole)                 // closes after midnight
        ->and($stay(null, 100))->toBe($whole);                           // unknown, or never closes
});

it('cuts a visit at closing time as long as half of it fits', function () {
    $visit = fn (int $arrival, int $dwell, array $windows = [[600, 1080]]) => RouteOptimizer::visit($windows, $arrival, $dwell);

    expect($visit(990, 90))->toBe(['wait' => 0, 'stay' => 90, 'closed' => false, 'closesAt' => null]) // done as the doors close
        ->and($visit(991, 90))->toBe(['wait' => 0, 'stay' => 89, 'closed' => false, 'closesAt' => 1080])
        ->and($visit(1035, 90))->toBe(['wait' => 0, 'stay' => 45, 'closed' => false, 'closesAt' => 1080])
        ->and($visit(1036, 90)['closed'])->toBeTrue()
        // half of an odd stay is not rounded down
        ->and($visit(1057, 45)['stay'])->toBe(23)
        ->and($visit(1058, 45)['closed'])->toBeTrue()
        // open for less time than the visit wants
        ->and($visit(540, 90, [[600, 660]]))->toBe(['wait' => 60, 'stay' => 60, 'closed' => false, 'closesAt' => 660])
        // past midnight
        ->and($visit(1500, 90, [[1080, 1560]]))->toBe(['wait' => 0, 'stay' => 60, 'closed' => false, 'closesAt' => 1560])
        // a shorter visit now beats hours at the door; too short a one does not
        ->and($visit(850, 75, [[720, 900], [1140, 1380]]))->toBe(['wait' => 0, 'stay' => 50, 'closed' => false, 'closesAt' => 900])
        ->and($visit(870, 75, [[720, 900], [1140, 1380]]))->toBe(['wait' => 270, 'stay' => 75, 'closed' => false, 'closesAt' => null]);
});

it('takes the order that cuts nothing when two are equally short', function () {
    $matrix = planeMatrix([[0, 0], [10, 0], [0, 10]]);
    $windows = [null, [[540, 690]]]; // stop 1 closes at 11:30: whole if first, 36 of 60 minutes if second

    expect(RouteOptimizer::bestLoop($matrix, [30, 60], $windows, 600)['order'])->toBe([1, 0]);
});

it('weighs a cut against the road', function (int $extraRoad, array $expected) {
    // 1 then 0 costs $extraRoad more minutes than 0 then 1, which loses 10 of stop 1's 60 minutes.
    $matrix = [[0, 10, 10 + $extraRoad], [10, 0, 10], [10, 10, 0]];
    $windows = [null, [[540, 700]]];

    expect(RouteOptimizer::bestLoop($matrix, [30, 60], $windows, 600)['order'])->toBe($expected);
})->with([
    'a little longer without a cut' => [4, [1, 0]],
    'as much longer as the cut takes' => [10, [1, 0]],
    'far longer without a cut' => [40, [0, 1]],
]);

it('goes on from the cut stay, not from the intended one', function () {
    // Stop 0 closes at 11:00, so its 90 minutes end after 60. Only then is stop 1 still open for its 60.
    $matrix = [[0, 0, 200], [0, 0, 10], [0, 10, 0]];
    $windows = [[[540, 660]], [[540, 730]]];

    expect(RouteOptimizer::cost([0, 1], $matrix, [90, 60], $windows, 600))
        ->toBe(10 + 30 + RouteOptimizer::CUT_PENALTY); // the road, and the 30 minutes lost at stop 0
});

it('finds the true best order whatever the opening hours', function () {
    // The same rules, written the slow way: walk the clock forward minute by minute.
    $slowly = function (array $order, array $minutes, array $dwell, array $windows, int $clock): int {
        $at = 0;
        $cost = 0;
        foreach ($order as $stop) {
            $clock += $minutes[$at][$stop + 1];
            $cost += $minutes[$at][$stop + 1];
            $at = $stop + 1;

            $open = fn (int $minute) => $windows[$stop] === null
                || array_filter($windows[$stop], fn (array $w) => $minute >= $w[0] && $minute < $w[1]) !== [];

            for ($enter = $clock; $enter < 2880; $enter++) {
                for ($stay = 0; $stay < $dwell[$stop] && $open($enter + $stay); $stay++);
                if ($stay * 2 >= $dwell[$stop]) {
                    $lost = $dwell[$stop] - $stay;
                    $cost += $enter - $clock + ($lost > 0 ? $lost + RouteOptimizer::CUT_PENALTY : 0);
                    $clock = $enter + $stay;

                    continue 2;
                }
            }

            $cost += RouteOptimizer::CLOSED_PENALTY;
            $clock += $dwell[$stop];
        }

        return $cost + $minutes[$at][0];
    };

    $orders = function (array $left) use (&$orders): array {
        return $left === [] ? [[]] : array_merge(...array_map(
            fn (int $first) => array_map(fn (array $rest) => [$first, ...$rest], $orders(array_values(array_diff($left, [$first])))), $left,
        ));
    };

    mt_srand(11);
    $hours = [
        null, [], [[600, 1080]], [[540, 1020]], [[720, 1380]], [[1080, 1560]], // late bar, until 02:00
        [[720, 900], [1140, 1380]], [[0, 120], [1080, 1560]], [[1020, 1440]],
    ];

    foreach (range(1, 40) as $_) {
        $count = mt_rand(2, 4);
        $matrix = planeMatrix(array_map(fn () => [mt_rand(0, 40), mt_rand(0, 40)], range(0, $count)));
        $dwell = array_map(fn () => mt_rand(10, 120), range(1, $count));
        $windows = array_map(fn () => $hours[array_rand($hours)], range(1, $count));
        $start = mt_rand(0, 1439);

        $costs = array_map(fn (array $order) => $slowly($order, $matrix, $dwell, $windows, $start), $orders(range(0, $count - 1)));
        $best = RouteOptimizer::bestLoop($matrix, $dwell, $windows, $start);

        expect($best['cost'])->toBe(min($costs))
            ->and($slowly($best['order'], $matrix, $dwell, $windows, $start))->toBe($best['cost'])
            ->and(RouteOptimizer::cost($best['order'], $matrix, $dwell, $windows, $start))->toBe($best['cost']);
    }
});

it('still returns a complete order when nothing can be visited in time', function () {
    $matrix = planeMatrix([[0, 0], [10, 0], [20, 0]]);

    $best = RouteOptimizer::bestLoop($matrix, [30, 30], [[[0, 10]], [[0, 10]]], 600);

    expect($best['order'])->toHaveCount(2)->and($best['cost'])->toBeGreaterThan(RouteOptimizer::CLOSED_PENALTY);
});

it('solves eight stops quickly', function () {
    mt_srand(7);
    $points = array_map(fn () => [mt_rand(0, 200), mt_rand(0, 200)], range(0, 8));
    $started = microtime(true);

    $best = RouteOptimizer::bestLoop(planeMatrix($points), array_fill(0, 8, 30), array_fill(0, 8, null), 540);

    expect(count(array_unique($best['order'])))->toBe(8)->and(microtime(true) - $started)->toBeLessThan(2.0);
});

it('solves eight stops quickly when they all close early', function () {
    mt_srand(7);
    $points = array_map(fn () => [mt_rand(0, 60), mt_rand(0, 60)], range(0, 8));
    $started = microtime(true);

    $best = RouteOptimizer::bestLoop(planeMatrix($points), array_fill(0, 8, 90), array_fill(0, 8, [[600, 1020]]), 540);

    expect(count(array_unique($best['order'])))->toBe(8)->and(microtime(true) - $started)->toBeLessThan(2.0);
});

describe('DayAdvice::fromUntrusted', function () {
    $defaults = ['a' => 45, 'b' => 90, 'c' => 40];

    it('keeps a valid proposal', function () use ($defaults) {
        $advice = DayAdvice::fromUntrusted(['headline' => 'Museums, then lunch.', 'stops' => [
            ['id' => 'b', 'dwellMinutes' => 120, 'note' => 'Start here.'],
            ['id' => 'a', 'dwellMinutes' => 30, 'note' => ''],
            ['id' => 'c', 'dwellMinutes' => 50, 'note' => 'Lunch.'],
        ]], $defaults);

        expect($advice->order)->toBe(['b', 'a', 'c'])->and($advice->dwell)->toBe(['b' => 120, 'a' => 30, 'c' => 50])
            ->and($advice->notes['c'])->toBe('Lunch.')->and($advice->headline)->toBe('Museums, then lunch.');
    });

    it('drops invented and repeated stops, restores missing ones and clamps everything', function () use ($defaults) {
        $advice = DayAdvice::fromUntrusted(['headline' => str_repeat('h', 500), 'stops' => [
            ['id' => 'ghost', 'dwellMinutes' => 60, 'note' => 'x'],
            ['id' => 'c', 'dwellMinutes' => 9000, 'note' => str_repeat('n', 500)],
            ['id' => 'c', 'dwellMinutes' => 20, 'note' => 'again'],
            ['id' => 'a', 'dwellMinutes' => -5],
            'junk',
        ]], $defaults);

        expect($advice->order)->toBe(['c', 'a', 'b'])
            ->and($advice->dwell)->toBe(['c' => 240, 'a' => 10, 'b' => 90])
            ->and(mb_strlen($advice->notes['c']))->toBe(200)
            ->and(mb_strlen($advice->headline))->toBe(200);
    });

    it('falls back entirely to defaults on garbage', function () use ($defaults) {
        expect(DayAdvice::fromUntrusted(['stops' => 'nope'], $defaults)->dwell)->toBe($defaults);
    });
});
