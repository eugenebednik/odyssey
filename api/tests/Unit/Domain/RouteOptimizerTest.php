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
    expect(RouteOptimizer::doorCost([[720, 900], [1140, 1380]], 960, 60))->toBe([180, 0])
        ->and(RouteOptimizer::doorCost([[720, 900]], 960, 60))->toBe([0, RouteOptimizer::CLOSED_PENALTY])
        ->and(RouteOptimizer::doorCost([[1080, 1500]], 1430, 60))->toBe([0, 0])  // closes after midnight
        ->and(RouteOptimizer::doorCost(null, 100, 60))->toBe([0, 0]);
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
