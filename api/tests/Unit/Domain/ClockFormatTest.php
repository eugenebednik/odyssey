<?php

use App\Domain\ClockFormat;

it('rewrites every clock time in a sentence', function (string $written, string $shown) {
    expect(ClockFormat::sentence($written, '12h'))->toBe($shown)
        ->and(ClockFormat::sentence($written, '24h'))->toBe($written);
})->with([
    'afternoon' => ['4 places for museums nearby — 3 open at 14:20.', '4 places for museums nearby — 3 open at 2:20 PM.'],
    'morning' => ['Quiet until 09:30, busy after.', 'Quiet until 9:30 AM, busy after.'],
    'noon and midnight' => ['Open 12:00–00:00.', 'Open 12:00 PM–12:00 AM.'],
    'midnight close' => ['Open until 24:00.', 'Open until 12:00 AM.'],
    'in brackets' => ['Free on Sundays (after 16:00).', 'Free on Sundays (after 4:00 PM).'],
]);

it('leaves alone what is not a 24-hour clock time', function (string $text) {
    expect(ClockFormat::sentence($text, '12h'))->toBe($text);
})->with([
    'already 12-hour' => ['Open 10:30–11:30 PM.'],
    'already 12-hour, with dots' => ['Doors at 10:30 p.m. sharp.'],
    'a score' => ['Ends 3:2 after extra time.'],
    'a duration' => ['A 01:20:45 film loop.'],
    'not a time' => ['Room 25:10, shelf 10:75.'],
    'no time at all' => ['Closed today — two open late tomorrow.'],
]);
