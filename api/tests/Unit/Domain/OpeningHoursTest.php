<?php

use App\Domain\HoursResult;
use App\Domain\LocalDateTime;
use App\Domain\OpeningHours;

function hoursAt(?array $regular, string $at, ?array $current = null): HoursResult
{
    return OpeningHours::evaluate($regular, $current, LocalDateTime::parse($at));
}

it('reports open with the closing time', function () {
    $hours = hoursAt(daily(10, 18), '2026-09-20T14:20');

    expect($hours->status)->toBe('open')
        ->and($hours->statusText)->toBe('Open until 18:00')
        ->and($hours->alwaysOpen)->toBeFalse()
        ->and($hours->today)->toBe([['open' => '10:00', 'close' => '18:00']])
        ->and($hours->isOpen())->toBeTrue();
});

it('flags venues closing within 90 minutes', function (string $at, string $status) {
    expect(hoursAt(daily(10, 18), $at)->status)->toBe($status);
})->with([
    '91 min left' => ['2026-09-20T16:29', 'open'],
    '90 min left' => ['2026-09-20T16:30', 'closing_soon'],
    '1 min left' => ['2026-09-20T17:59', 'closing_soon'],
    'at closing' => ['2026-09-20T18:00', 'closed'],
]);

it('writes the closing-soon label like the design', function () {
    expect(hoursAt(daily(10, 18), '2026-09-20T17:00')->statusText)->toBe('Closing soon · 18:00');
});

it('honours a custom closing-soon threshold', function () {
    $result = OpeningHours::evaluate(daily(10, 18), null, LocalDateTime::parse('2026-09-20T17:00'), 30);

    expect($result->status)->toBe('open');
});

it('says when a venue opens later today', function () {
    $hours = hoursAt(daily(17, 23), '2026-09-20T14:20');

    expect($hours->status)->toBe('closed')
        ->and($hours->statusText)->toBe('Opens 17:00')
        ->and($hours->isOpen())->toBeFalse();
});

it('says closed for today after the last window', function () {
    expect(hoursAt(daily(9, 17), '2026-09-20T19:00')->statusText)->toBe('Closed for today');
});

it('treats a period without a close as always open', function () {
    $hours = hoursAt([['open' => ['day' => 0, 'hour' => 0, 'minute' => 0]]], '2026-09-23T03:00');

    expect($hours->status)->toBe('open')
        ->and($hours->statusText)->toBe('Always open')
        ->and($hours->alwaysOpen)->toBeTrue()
        ->and($hours->today)->toBe([['open' => '00:00', 'close' => '24:00']]);
});

it('returns unknown when there is no hours data', function () {
    $hours = hoursAt(null, '2026-09-20T14:20');

    expect($hours->status)->toBe('unknown')
        ->and($hours->statusText)->toBe('Hours unavailable')
        ->and($hours->today)->toBe([]);
});

it('handles venues that close after midnight', function () {
    $bar = daily(18, 2);

    $evening = hoursAt($bar, '2026-09-20T23:30');
    expect($evening->status)->toBe('open')
        ->and($evening->statusText)->toBe('Open until 02:00')
        // close <= open tells clients "after midnight"
        ->and($evening->today)->toContain(['open' => '18:00', 'close' => '02:00']);

    $afterMidnight = hoursAt($bar, '2026-09-21T01:00');
    expect($afterMidnight->status)->toBe('closing_soon')
        ->and($afterMidnight->statusText)->toBe('Closing soon · 02:00')
        // yesterday's spill-over shows up as its own window today
        ->and($afterMidnight->today[0])->toBe(['open' => '00:00', 'close' => '02:00']);

    expect(hoursAt($bar, '2026-09-21T03:00')->statusText)->toBe('Opens 18:00');
});

it('wraps the week for a Saturday night into Sunday', function () {
    $saturdayOnly = [[
        'open' => ['day' => 6, 'hour' => 22, 'minute' => 0],
        'close' => ['day' => 0, 'hour' => 4, 'minute' => 0],
    ]];

    // 2026-09-20 is a Sunday
    expect(hoursAt($saturdayOnly, '2026-09-20T01:00')->isOpen())->toBeTrue()
        ->and(hoursAt($saturdayOnly, '2026-09-20T05:00')->statusText)->toBe('Closed for today')
        ->and(hoursAt($saturdayOnly, '2026-09-19T23:00')->statusText)->toBe('Open until 04:00');
});

it('supports split shifts', function () {
    $lunchAndDinner = array_merge(daily(12, 15), daily(19, 23));

    $between = hoursAt($lunchAndDinner, '2026-09-20T16:00');
    expect($between->status)->toBe('closed')
        ->and($between->statusText)->toBe('Opens 19:00')
        ->and($between->today)->toBe([
            ['open' => '12:00', 'close' => '15:00'],
            ['open' => '19:00', 'close' => '23:00'],
        ]);
});

it('is closed all day when the weekday has no period', function () {
    $weekdaysOnly = array_values(array_filter(daily(9, 17), fn (array $p) => ! in_array($p['open']['day'], [0, 6], true)));

    $sunday = hoursAt($weekdaysOnly, '2026-09-20T12:00');
    expect($sunday->status)->toBe('closed')
        ->and($sunday->statusText)->toBe('Closed for today')
        ->and($sunday->today)->toBe([]);

    expect(hoursAt($weekdaysOnly, '2026-09-21T12:00')->status)->toBe('open');
});

it('formats a midnight close as 24:00', function () {
    $untilMidnight = array_map(fn (int $day) => [
        'open' => ['day' => $day, 'hour' => 17, 'minute' => 0],
        'close' => ['day' => ($day + 1) % 7, 'hour' => 0, 'minute' => 0],
    ], range(0, 6));

    $hours = hoursAt($untilMidnight, '2026-09-20T20:00');
    expect($hours->today)->toBe([['open' => '17:00', 'close' => '24:00']])
        ->and($hours->statusText)->toBe('Open until 24:00');
});

it('prefers dated holiday hours when they cover the requested date', function () {
    $date = fn (int $day) => ['year' => 2026, 'month' => 9, 'day' => $day];
    // Holiday week: closed on Sunday the 20th, open Monday the 21st.
    $current = [[
        'open' => ['day' => 6, 'hour' => 10, 'minute' => 0, 'date' => $date(19)],
        'close' => ['day' => 6, 'hour' => 18, 'minute' => 0, 'date' => $date(19)],
    ], [
        'open' => ['day' => 1, 'hour' => 10, 'minute' => 0, 'date' => $date(21)],
        'close' => ['day' => 1, 'hour' => 18, 'minute' => 0, 'date' => $date(21)],
    ]];

    expect(hoursAt(daily(10, 18), '2026-09-20T12:00', $current)->status)->toBe('closed')
        // outside the dated window the regular hours apply again
        ->and(hoursAt(daily(10, 18), '2026-10-04T12:00', $current)->status)->toBe('open')
        // dated hours are better than nothing when regular hours are missing
        ->and(hoursAt(null, '2026-10-05T12:00', $current)->status)->toBe('open');
});

it('ranks open before unknown before closed', function () {
    $rank = fn (string $status) => (new HoursResult($status, '', false, []))->rank();

    expect($rank('open'))->toBeLessThan($rank('closing_soon'))
        ->and($rank('closing_soon'))->toBeLessThan($rank('unknown'))
        ->and($rank('unknown'))->toBeLessThan($rank('closed'));
});
