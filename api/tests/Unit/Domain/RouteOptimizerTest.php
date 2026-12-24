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
        // half of an odd stay is not rounded down
        ->and(RouteOptimizer::tooShort($visit(1057, 45), 45))->toBeFalse()
        ->and(RouteOptimizer::tooShort($visit(1058, 45), 45))->toBeTrue()
        // open for less time than the visit wants
        ->and($visit(540, 90, [[600, 660]]))->toBe(['wait' => 60, 'stay' => 60, 'closed' => false, 'closesAt' => 660])
        // past midnight
        ->and($visit(1500, 90, [[1080, 1560]]))->toBe(['wait' => 0, 'stay' => 60, 'closed' => false, 'closesAt' => 1560])
        // a shorter visit now beats hours at the door; too short a one does not
        ->and($visit(850, 75, [[720, 900], [1140, 1380]]))->toBe(['wait' => 0, 'stay' => 50, 'closed' => false, 'closesAt' => 900])
        // or: an hour at the door is all anybody waits while the place is open
        ->and($visit(870, 75, [[720, 900], [930, 1380]]))->toBe(['wait' => 60, 'stay' => 75, 'closed' => false, 'closesAt' => null])
        ->and($visit(870, 75, [[720, 900], [931, 1380]]))->toBe(['wait' => 0, 'stay' => 30, 'closed' => false, 'closesAt' => 900])
        // or: less than the shortest visit there is, is no visit
        ->and($visit(885, 75, [[720, 900], [1140, 1380]]))->toBe(['wait' => 0, 'stay' => 15, 'closed' => false, 'closesAt' => 900])
        ->and($visit(886, 75, [[720, 900], [1140, 1380]]))->toBe(['wait' => 254, 'stay' => 75, 'closed' => false, 'closesAt' => null])
        // once it is shut, there is no other way
        ->and($visit(900, 75, [[720, 900], [1140, 1380]]))->toBe(['wait' => 240, 'stay' => 75, 'closed' => false, 'closesAt' => null]);
});

it('calls a place closed only when it is, not when little of the visit is left', function () {
    $visit = fn (int $arrival, int $dwell, array $windows = [[600, 1080]]) => RouteOptimizer::visit($windows, $arrival, $dwell);

    expect($visit(1050, 90))->toBe(['wait' => 0, 'stay' => 30, 'closed' => false, 'closesAt' => 1080])
        ->and($visit(1079, 90))->toBe(['wait' => 0, 'stay' => 1, 'closed' => false, 'closesAt' => 1080])
        ->and($visit(1080, 90))->toBe(['wait' => 0, 'stay' => 90, 'closed' => true, 'closesAt' => null])
        // eight hours wanted in a place that is open for three: it does open, so it is not closed
        ->and($visit(540, 480, [[600, 780]]))->toBe(['wait' => 60, 'stay' => 180, 'closed' => false, 'closesAt' => 780])
        // open now for a little is worth more than open later for a little
        ->and($visit(870, 480, [[720, 900], [1140, 1320]]))->toBe(['wait' => 0, 'stay' => 30, 'closed' => false, 'closesAt' => 900])
        // but not a minute of it
        ->and($visit(899, 480, [[720, 900], [1140, 1320]]))->toBe(['wait' => 241, 'stay' => 180, 'closed' => false, 'closesAt' => 1320]);
});

it('avoids an order that leaves less than half of a visit, and one that finds the door shut even more', function () {
    $cost = fn (int $road) => RouteOptimizer::cost([0], [[0, $road], [$road, 0]], [90], [[[540, 720]]], 600);
    $lostAnHour = 60;

    expect($cost(90))->toBe(180 + RouteOptimizer::SHORT_PENALTY + RouteOptimizer::CUT_PENALTY + $lostAnHour) // 30 of 90 min left
        ->and($cost(120))->toBe(240 + RouteOptimizer::CLOSED_PENALTY + RouteOptimizer::CUT_PENALTY + 90)     // shut
        // A day of eight short visits is still better than one with a locked door.
        ->and(RouteOptimizer::CLOSED_PENALTY)->toBeGreaterThan(8 * (RouteOptimizer::SHORT_PENALTY + RouteOptimizer::MEALS_APART + RouteOptimizer::MEAL_PENALTY));

    // Stop 1 closes at 12:00. Going there first is 100 minutes more on the road: too much to save
    // half of its 90 minutes, but not too much when one minute less would be left.
    $matrix = [[0, 10, 70], [10, 0, 20], [10, 60, 0]];
    $order = fn (int $firstStay) => RouteOptimizer::bestLoop($matrix, [$firstStay, 90], [null, [[540, 720]]], 600)['order'];
    expect($order(45))->toBe([0, 1])->and($order(46))->toBe([1, 0]);
});

describe('meals', function () {
    // Two stops as far apart as from the start, so nothing but the time of the meal decides.
    $matrix = planeMatrix([[0, 0], [10, 0], [0, 10]]);
    $order = fn (int $start, array $dwell, array $meals) => RouteOptimizer::bestLoop($matrix, $dwell, [null, null], $start, $meals)['order'];

    it('has lunch at lunchtime, not at ten in the morning', function () use ($order) {
        expect($order(600, [75, 90], [true, false]))->toBe([1, 0])
            ->and($order(600, [90, 75], [false, true]))->toBe([0, 1])
            // at noon the meal comes first
            ->and($order(720, [180, 75], [false, true]))->toBe([1, 0]);
    });

    it('has dinner in the evening', function () use ($order) {
        expect($order(960, [75, 90], [true, false]))->toBe([1, 0])      // 16:10 or 17:54
            ->and($order(1200, [75, 90], [true, false]))->toBe([0, 1]); // 20:10 or 21:54
    });

    it('knows the first and the last minute of each', function (int $start, bool $costs) {
        // One stop, no road: the meal starts at $start.
        $cost = RouteOptimizer::cost([0], [[0, 0], [0, 0]], [75], [null], $start, [true]);

        expect($cost)->toBe($costs ? RouteOptimizer::MEAL_PENALTY : 0);
    })->with([
        '11:14' => [674, true], '11:15' => [675, false], '14:30' => [870, false], '14:31' => [871, true],
        '17:29' => [1049, true], '17:30' => [1050, false], '21:00' => [1260, false], '21:01' => [1261, true],
        'noon, a day later' => [1440 + 720, false],
    ]);

    it('counts from when the visit starts, after a wait at the door', function () {
        $opensAtHalfPastEleven = [[690, 1380]];

        expect(RouteOptimizer::cost([0], [[0, 5], [5, 0]], [75], [$opensAtHalfPastEleven], 660, [true]))->toBe(10 + 25);
    });

    it('takes a detour for it, but not any detour', function (int $extraRoad, array $expected) {
        // The meal second costs $extraRoad more minutes on the road; first, it would be at 10:10.
        $matrix = [[0, 10, 10 + $extraRoad], [10, 0, 10], [10, 10, 0]];

        expect(RouteOptimizer::bestLoop($matrix, [75, 90], [null, null], 600, [true, false])['order'])->toBe($expected);
    })->with([
        'half an hour' => [30, [1, 0]],
        'an hour' => [60, [0, 1]],
    ]);

    it('changes nothing when no order can avoid it, or nothing is a meal', function () {
        $matrix = planeMatrix([[0, 0], [10, 0], [60, 0]]);
        $best = fn (array $meals) => RouteOptimizer::bestLoop($matrix, [20, 20], [null, null], 480, $meals);

        expect($best([true, true])['order'])->toBe($best([])['order'])
            // at an odd time both, and the second one 50 minutes after the first
            ->and($best([true, true])['cost'])->toBe($best([])['cost'] + 2 * RouteOptimizer::MEAL_PENALTY + RouteOptimizer::MEALS_APART - 50)
            ->and($best([false, false]))->toBe($best([]));
    });
});

it('does not put two meals straight after each other', function (int $start) {
    // Two museums, a place for lunch and one for dinner, all a few minutes apart.
    $matrix = planeMatrix([[0, 0], [5, 0], [0, 5], [-5, 0], [0, -5]]);
    $museum = [[600, 1080]];
    $restaurant = [[690, 1380]];
    $order = RouteOptimizer::bestLoop($matrix, [90, 75, 90, 75], [$museum, $restaurant, $museum, $restaurant], $start, [false, true, false, true])['order'];

    expect(abs(array_search(1, $order, true) - array_search(3, $order, true)))->toBeGreaterThan(1);
})->with(['10:00' => 600, '11:00' => 660, 'noon' => 720]);

it('sends nobody to a closed place to keep two meals apart', function (int $start, int $museums) {
    // The museums close at 18:00, and all of it is a few minutes apart: the last one is a short visit
    // before two dinners in a row, or a locked door between them.
    $matrix = planeMatrix([[0, 0], [5, 0], [0, 5], [-5, 0], [0, -5], [4, 4]]);
    $windows = [[[690, 1380]], [[690, 1380]], ...array_fill(0, $museums, [[600, 1080]])];
    $dwell = [75, 75, ...array_fill(0, $museums, 90)];
    $order = RouteOptimizer::bestLoop($matrix, $dwell, $windows, $start, [true, true, ...array_fill(0, $museums, false)])['order'];

    $clock = $start;
    $at = 0;
    foreach ($order as $stop) {
        $visit = RouteOptimizer::visit($windows[$stop], $clock + $matrix[$at][$stop + 1], $dwell[$stop]);
        expect($visit['closed'])->toBeFalse();
        $clock += $matrix[$at][$stop + 1] + $visit['wait'] + $visit['stay'];
        $at = $stop + 1;
    }
})->with(['two museums from 16:00' => [960, 2], 'two from 15:45' => [945, 2], 'three from 14:00' => [840, 3]]);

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
    $slowly = function (array $order, array $minutes, array $dwell, array $windows, int $clock, array $meals): int {
        $at = 0;
        $cost = 0;
        $ate = null;
        $tooSoon = function (int $stop, int $enter) use (&$ate, $meals): int {
            return $meals[$stop] && $ate !== null ? max(0, 180 - ($enter - $ate)) : 0;
        };
        foreach ($order as $stop) {
            $clock += $minutes[$at][$stop + 1];
            $cost += $minutes[$at][$stop + 1];
            $at = $stop + 1;

            $open = fn (int $minute) => $windows[$stop] === null
                || array_filter($windows[$stop], fn (array $w) => $minute >= $w[0] && $minute < $w[1]) !== [];

            // The first minute from which so much of the visit fits.
            $first = function (float $atLeast) use ($open, $dwell, $stop, $clock): ?array {
                for ($enter = $clock; $enter < 2880; $enter++) {
                    for ($stay = 0; $stay < $dwell[$stop] && $open($enter + $stay); $stay++);
                    if ($stay >= $atLeast) {
                        return [$enter, $stay];
                    }
                }

                return null;
            };

            // Half of it, unless a quarter of an hour fits more than an hour sooner. Without either, the
            // first minute it is open at all.
            $half = $first($dwell[$stop] / 2);
            $quarterHour = $first(15);
            $takes = $half !== null && ($quarterHour === null || $half[0] <= $quarterHour[0] + 60) ? $half : $quarterHour ?? $first(1);
            if ($takes !== null) {
                [$enter, $stay] = $takes;
                $lost = $dwell[$stop] - $stay;
                $atMealTime = ($enter % 1440 >= 675 && $enter % 1440 <= 870) || ($enter % 1440 >= 1050 && $enter % 1440 <= 1260);
                $cost += $enter - $clock + ($lost > 0 ? $lost + RouteOptimizer::CUT_PENALTY : 0)
                    + ($stay < $dwell[$stop] / 2 ? RouteOptimizer::SHORT_PENALTY : 0)
                    + ($meals[$stop] && ! $atMealTime ? RouteOptimizer::MEAL_PENALTY : 0) + $tooSoon($stop, $enter);
                $clock = $enter + $stay;
                $ate = $meals[$stop] ? $clock : $ate;

                continue;
            }

            $cost += RouteOptimizer::CLOSED_PENALTY + RouteOptimizer::CUT_PENALTY + $dwell[$stop] + ($meals[$stop] ? RouteOptimizer::MEAL_PENALTY : 0) + $tooSoon($stop, $clock);
            $clock += $dwell[$stop];
            $ate = $meals[$stop] ? $clock : $ate;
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
        [[780, 810]], // open for half an hour
    ];

    foreach (range(1, 40) as $_) {
        $count = mt_rand(2, 4);
        $matrix = planeMatrix(array_map(fn () => [mt_rand(0, 40), mt_rand(0, 40)], range(0, $count)));
        $dwell = array_map(fn () => mt_rand(10, 120), range(1, $count));
        $windows = array_map(fn () => $hours[array_rand($hours)], range(1, $count));
        $meals = array_map(fn () => mt_rand(0, 2) === 0, range(1, $count));
        $start = mt_rand(0, 1439);

        $costs = array_map(fn (array $order) => $slowly($order, $matrix, $dwell, $windows, $start, $meals), $orders(range(0, $count - 1)));
        $best = RouteOptimizer::bestLoop($matrix, $dwell, $windows, $start, $meals);

        expect($best['cost'])->toBe(min($costs))
            ->and($slowly($best['order'], $matrix, $dwell, $windows, $start, $meals))->toBe($best['cost'])
            ->and(RouteOptimizer::cost($best['order'], $matrix, $dwell, $windows, $start, $meals))->toBe($best['cost']);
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
            ->and($advice->dwell)->toBe(['c' => 240, 'a' => 15, 'b' => 90])
            ->and(mb_strlen($advice->notes['c']))->toBe(200)
            ->and(mb_strlen($advice->headline))->toBe(200);
    });

    it('falls back entirely to defaults on garbage', function () use ($defaults) {
        expect(DayAdvice::fromUntrusted(['stops' => 'nope'], $defaults)->dwell)->toBe($defaults);
    });

    it('believes a yes or no about meals, and nothing else', function () use ($defaults) {
        $advice = DayAdvice::fromUntrusted(['stops' => [
            ['id' => 'a', 'dwellMinutes' => 60, 'note' => '', 'meal' => true],
            ['id' => 'b', 'dwellMinutes' => 60, 'note' => '', 'meal' => 'true'],
        ]], $defaults, ['a' => false, 'c' => true]);

        expect($advice->meals)->toBe(['a' => true, 'b' => false, 'c' => true]);
    });
});
