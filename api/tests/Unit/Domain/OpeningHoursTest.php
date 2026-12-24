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

/*
 * The dated hours as Google sends them (Places API, `currentOpeningHours`): the seven days from the
 * day it was asked, cut off at both ends with `truncated`, and no period at all for a day it is shut.
 */

/** @return array{day: int, hour: int, minute: int, date: array{year: int, month: int, day: int}} */
function datedPoint(string $date, int $hour, int $minute = 0, bool $truncated = false): array
{
    [$year, $month, $day] = array_map('intval', explode('-', $date));

    return ['day' => LocalDateTime::parse($date.'T00:00')->dayOfWeek(), 'hour' => $hour, 'minute' => $minute,
        'date' => ['year' => $year, 'month' => $month, 'day' => $day]] + ($truncated ? ['truncated' => true] : []);
}

/** The same hours on each of these dates. @param list<string> $dates */
function dated(array $dates, int $open, int $close): array
{
    return array_map(fn (string $date) => ['open' => datedPoint($date, $open), 'close' => datedPoint($date, $close)], $dates);
}

/** @return array<string, string> "10:00–18:00" per date, "" when shut */
function weekAt(?array $regular, ?array $current, string $at): array
{
    return array_map(
        fn (array $windows) => implode(', ', array_map(fn (array $w) => $w['open'].'–'.$w['close'], $windows)),
        array_column(OpeningHours::week($regular, $current, LocalDateTime::parse($at)), 'windows', 'date'),
    );
}

describe('the days after', function () {
    // Christmas week 2026, asked on Wednesday the 23rd: shut on the 25th, short hours on the 24th.
    $christmasWeek = [
        ...dated(['2026-12-23'], 10, 18), ...dated(['2026-12-24'], 10, 14),
        ...dated(['2026-12-26', '2026-12-27', '2026-12-28', '2026-12-29'], 10, 18),
    ];

    it('gives seven dates with the holidays in them', function () use ($christmasWeek) {
        expect(weekAt(daily(10, 18), $christmasWeek, '2026-12-23T12:40'))->toBe([
            '2026-12-23' => '10:00–18:00', '2026-12-24' => '10:00–14:00', '2026-12-25' => '',
            '2026-12-26' => '10:00–18:00', '2026-12-27' => '10:00–18:00', '2026-12-28' => '10:00–18:00', '2026-12-29' => '10:00–18:00',
        ]);
    });

    it('starts at the date asked for, and goes on with the ordinary hours after the dated ones', function () {
        // Closed on Thursdays, and on the 29th for once.
        $noThursday = array_values(array_filter(daily(10, 18), fn (array $p) => $p['open']['day'] !== 4));
        $current = dated(['2026-12-23', '2026-12-25', '2026-12-26', '2026-12-27', '2026-12-28'], 11, 16);

        expect(weekAt($noThursday, $current, '2026-12-27T10:00'))->toBe([
            '2026-12-27' => '11:00–16:00', '2026-12-28' => '11:00–16:00', '2026-12-29' => '',
            '2026-12-30' => '10:00–18:00', '2026-12-31' => '', '2027-01-01' => '10:00–18:00', '2027-01-02' => '10:00–18:00',
        ]);
    });

    it('knows a holiday on the very day it is asked, when Google sends nothing for it', function () {
        // Asked on the 25th: the first of the seven days has no period.
        $current = dated(['2026-12-26', '2026-12-27', '2026-12-28', '2026-12-29', '2026-12-30', '2026-12-31'], 10, 18);
        $hours = hoursAt(daily(10, 18), '2026-12-25T12:00', $current);

        expect($hours->status)->toBe('closed')->and($hours->today)->toBe([])
            ->and(weekAt(daily(10, 18), $current, '2026-12-25T12:00'))->toMatchArray(['2026-12-25' => '', '2026-12-26' => '10:00–18:00', '2026-12-31' => '10:00–18:00']);
    });

    it('knows a holiday on the last of the seven days', function () {
        // Asked on the 19th for the 19th: the 25th is the last of the seven.
        $current = dated(['2026-12-19', '2026-12-20', '2026-12-21', '2026-12-22', '2026-12-23', '2026-12-24'], 10, 18);

        expect(weekAt(daily(10, 18), $current, '2026-12-19T12:00')['2026-12-25'])->toBe('');
    });

    it('puts the hours after midnight on the date they are on', function () {
        // A bar, 18:00 to 02:00, asked on Wednesday: Google cuts Tuesday's night off at both ends.
        $dates = ['2026-12-23', '2026-12-24', '2026-12-25', '2026-12-26', '2026-12-27', '2026-12-28', '2026-12-29'];
        $current = [['open' => datedPoint('2026-12-23', 0, 0, true), 'close' => datedPoint('2026-12-23', 2)]];
        foreach ($dates as $i => $date) {
            $current[] = ['open' => datedPoint($date, 18), 'close' => isset($dates[$i + 1]) ? datedPoint($dates[$i + 1], 2) : datedPoint($date, 23, 59, true)];
        }
        $everyNight = array_fill_keys($dates, '00:00–02:00, 18:00–02:00');

        expect(weekAt(daily(18, 2), $current, '2026-12-23T20:00'))->toBe($everyNight)
            ->and(weekAt(daily(18, 2), null, '2026-12-23T20:00'))->toBe($everyNight)
            ->and(hoursAt(daily(18, 2), '2026-12-29T23:30', $current)->statusText)->toBe('Open until 02:00')
            // Without the ordinary hours nobody knows how long the last night is.
            ->and(weekAt(null, $current, '2026-12-23T20:00')['2026-12-29'])->toBe('00:00–02:00, 18:00–24:00');
    });

    it('knows a place that never shuts, whichever way Google says it', function (?array $regular, ?array $current) {
        $hours = hoursAt($regular, '2026-12-29T23:30', $current);

        expect($hours->alwaysOpen)->toBeTrue()
            ->and($hours->statusText)->toBe('Always open')
            ->and(array_values(array_unique(weekAt($regular, $current, '2026-12-23T12:00'))))->toBe(['00:00–24:00']);
    })->with(function () {
        $regular = [['open' => ['day' => 0, 'hour' => 0, 'minute' => 0]]];
        $current = [['open' => datedPoint('2026-12-23', 0, 0, true), 'close' => datedPoint('2026-12-29', 23, 59, true)]];

        return ['weekly' => [$regular, null], 'dated' => [null, $current], 'both' => [$regular, $current]];
    });

    it('believes a day off at a place that otherwise never shuts', function () {
        $regular = [['open' => ['day' => 0, 'hour' => 0, 'minute' => 0]]];
        $current = [
            ['open' => datedPoint('2026-12-23', 0, 0, true), 'close' => datedPoint('2026-12-25', 0)],
            ['open' => datedPoint('2026-12-26', 0), 'close' => datedPoint('2026-12-29', 23, 59, true)],
        ];

        expect(weekAt($regular, $current, '2026-12-23T12:00'))->toMatchArray(['2026-12-24' => '00:00–24:00', '2026-12-25' => '', '2026-12-26' => '00:00–24:00'])
            // Not "always", then: the clients take that word for every one of these days.
            ->and(hoursAt($regular, '2026-12-23T12:00', $current)->alwaysOpen)->toBeFalse()
            ->and(hoursAt($regular, '2026-12-25T12:00', $current)->status)->toBe('closed');
    });

    it('calls midnight the end only when the next date does not begin open', function (string $at, string $status, string $text) {
        // Around the clock, but for Christmas Day and the last hours of the 27th.
        $regular = [['open' => ['day' => 0, 'hour' => 0, 'minute' => 0]]];
        $current = [
            ['open' => datedPoint('2026-12-23', 0, 0, true), 'close' => datedPoint('2026-12-25', 0)],
            ['open' => datedPoint('2026-12-26', 0), 'close' => datedPoint('2026-12-27', 22)],
            ['open' => datedPoint('2026-12-28', 0), 'close' => datedPoint('2026-12-29', 23, 59, true)],
        ];

        expect(hoursAt($regular, $at, $current))->toMatchObject(['alwaysOpen' => false, 'status' => $status, 'statusText' => $text]);
    })->with([
        'open through the next day' => ['2026-12-23T12:00', 'open', 'Open past midnight'],
        'the same, late in the evening' => ['2026-12-23T22:45', 'open', 'Open past midnight'],
        'the night it does shut' => ['2026-12-24T12:00', 'open', 'Open until 24:00'],
        'shortly before' => ['2026-12-24T22:45', 'closing_soon', 'Closing soon · 24:00'],
        'until some time the next day' => ['2026-12-26T23:30', 'open', 'Open until 22:00'],
    ]);

    it('joins two openings that meet at midnight', function () {
        // Friday 18:00 to midnight, and Saturday from midnight to 02:00: one evening, said in two parts.
        $regular = [
            ['open' => ['day' => 5, 'hour' => 18, 'minute' => 0], 'close' => ['day' => 6, 'hour' => 0, 'minute' => 0]],
            ['open' => ['day' => 6, 'hour' => 0, 'minute' => 0], 'close' => ['day' => 6, 'hour' => 2, 'minute' => 0]],
        ];

        expect(hoursAt($regular, '2026-12-25T23:30'))->toMatchObject(['status' => 'open', 'statusText' => 'Open until 02:00'])
            ->and(hoursAt($regular, '2026-12-26T01:30'))->toMatchObject(['status' => 'closing_soon', 'statusText' => 'Closing soon · 02:00'])
            ->and(hoursAt($regular, '2026-12-25T23:30')->today)->toBe([['open' => '18:00', 'close' => '24:00']]);
    });

    it('begins with what `today` says', function (array $regular, string $at) {
        expect(OpeningHours::week($regular, null, LocalDateTime::parse($at))[0]['windows'])->toBe(hoursAt($regular, $at)->today);
    })->with([
        'day' => [daily(10, 18), '2026-12-23T12:00'],
        'bar, past midnight' => [daily(18, 2), '2026-12-23T01:00'],
        'split' => [array_merge(daily(12, 15), daily(19, 23)), '2026-12-23T16:00'],
    ]);

    it('counts on over a month, a leap day and a clock change', function (string $at, string $last) {
        expect(array_key_last(weekAt(daily(10, 18), null, $at)))->toBe($last);
    })->with([['2026-12-28T10:00', '2027-01-03'], ['2028-02-26T10:00', '2028-03-03'], ['2026-10-22T23:59', '2026-10-28'], ['2026-03-26T00:00', '2026-04-01']]);
});

describe('an ordinary week', function () {
    it('runs from Monday to Sunday', function () {
        $closedMondays = array_values(array_filter(daily(10, 18), fn (array $p) => $p['open']['day'] !== 1));
        $usual = OpeningHours::usual($closedMondays);

        expect(array_column($usual, 'weekday'))->toBe([1, 2, 3, 4, 5, 6, 7])
            ->and($usual[0]['windows'])->toBe([])
            ->and($usual[6])->toBe(['weekday' => 7, 'windows' => [['open' => '10:00', 'close' => '18:00']]]);
    });

    it('puts Saturday night into Sunday', function () {
        $saturdayOnly = [['open' => ['day' => 6, 'hour' => 22, 'minute' => 0], 'close' => ['day' => 0, 'hour' => 4, 'minute' => 0]]];
        $usual = array_column(OpeningHours::usual($saturdayOnly), 'windows', 'weekday');

        expect($usual[6])->toBe([['open' => '22:00', 'close' => '04:00']])->and($usual[7])->toBe([['open' => '00:00', 'close' => '04:00']])
            ->and($usual[1])->toBe([]);
    });

    it('is unknown on its own when only the coming days are known', function () {
        expect(OpeningHours::usual(null))->toBeNull()
            ->and(OpeningHours::week(null, null, LocalDateTime::parse('2026-12-23T12:00')))->toBeNull()
            ->and(OpeningHours::week(null, dated(['2026-12-23'], 10, 18), LocalDateTime::parse('2026-12-23T12:00')))->toHaveCount(7);
    });
});
