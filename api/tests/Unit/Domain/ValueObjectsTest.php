<?php

use App\Domain\Coordinates;
use App\Domain\LocalDateTime;
use App\Domain\Place;
use App\Domain\Radius;

describe('LocalDateTime', function () {
    it('parses wall-clock time', function () {
        $at = LocalDateTime::parse('2026-09-20T14:05');

        expect($at->dayOfWeek())->toBe(0) // Sunday
            ->and($at->weekdayName())->toBe('Sunday')
            ->and($at->minuteOfDay())->toBe(845)
            ->and($at->dateKey())->toBe(20260920)
            ->and($at->date())->toBe('2026-09-20')
            ->and($at->time())->toBe('14:05')
            ->and((string) $at)->toBe('2026-09-20T14:05');
    });

    it('rejects anything that is not a real local date-time', function (string $value) {
        expect(LocalDateTime::isValid($value))->toBeFalse()
            ->and(fn () => LocalDateTime::parse($value))->toThrow(InvalidArgumentException::class);
    })->with([
        'with seconds' => '2026-09-20T14:05:00',
        'with offset' => '2026-09-20T14:05Z',
        'space separator' => '2026-09-20 14:05',
        'Feb 30' => '2026-02-30T10:00',
        'month 13' => '2026-13-01T10:00',
        'hour 24' => '2026-09-20T24:00',
        'minute 60' => '2026-09-20T10:60',
        'empty' => '',
        'injection' => "2026-09-20T14:05\n",
    ]);

    it('accepts leap days only in leap years', function () {
        expect(LocalDateTime::isValid('2028-02-29T09:00'))->toBeTrue()
            ->and(LocalDateTime::isValid('2026-02-29T09:00'))->toBeFalse();
    });

    it('names the part of the day', function (string $time, string $part) {
        expect(LocalDateTime::parse("2026-09-20T$time")->partOfDay())->toBe($part);
    })->with([
        ['04:59', 'night'], ['05:00', 'morning'], ['12:00', 'afternoon'],
        ['17:00', 'evening'], ['21:00', 'night'],
    ]);
});

describe('Coordinates', function () {
    it('measures great-circle distance', function () {
        $lisbon = new Coordinates(38.7223, -9.1393);
        $porto = new Coordinates(41.1579, -8.6291);

        expect($lisbon->distanceTo($porto))->toBeGreaterThan(273_000)->toBeLessThan(276_000)
            ->and($lisbon->distanceTo($lisbon))->toBe(0.0);
    });

    it('rounds for cache keys and output', function () {
        $point = new Coordinates(38.71184567, -9.13004321);

        expect($point->rounded(3)->lat)->toBe(38.712)
            ->and($point->rounded(3)->lng)->toBe(-9.13)
            ->and($point->toArray())->toBe(['lat' => 38.711846, 'lng' => -9.130043]);
    });

    it('rejects impossible coordinates', function (float $lat, float $lng) {
        expect(fn () => new Coordinates($lat, $lng))->toThrow(InvalidArgumentException::class);
    })->with([[90.1, 0], [-90.1, 0], [0, 180.1], [0, -180.1]]);
});

describe('Radius', function () {
    it('converts to metres', function () {
        expect((new Radius(2, 'km'))->meters())->toBe(2000)
            ->and((new Radius(0.5, 'km'))->meters())->toBe(500)
            ->and((new Radius(1, 'mi'))->meters())->toBe(1609)
            ->and((new Radius(10, 'mi'))->meters())->toBe(16093);
    });

    it('rejects bad input', function (float $value, string $unit) {
        expect(fn () => new Radius($value, $unit))->toThrow(InvalidArgumentException::class);
    })->with([[0, 'km'], [-1, 'mi'], [1, 'yards']]);
});

describe('Place', function () {
    it('round-trips through an array for caching', function () {
        $place = new Place(
            id: 'abc', name: 'Museum', location: new Coordinates(1.5, 2.5), kind: 'Art museum',
            types: ['museum'], address: 'Street 1', rating: 4.6, ratingCount: 120, priceLevel: 2,
            regularPeriods: daily(10, 18), editorialSummary: 'Nice.', googleMapsUrl: 'https://maps.example/x',
        );

        expect(Place::fromArray($place->toArray()))->toEqual($place);
    });

    it('scores popular, well-rated places higher', function () {
        $make = fn (?float $rating, ?int $count) => new Place('x', 'x', new Coordinates(0, 0), rating: $rating, ratingCount: $count);

        expect($make(4.5, 5000)->popularityScore())->toBeGreaterThan($make(4.9, 12)->popularityScore())
            ->and($make(4.5, 100)->popularityScore())->toBeGreaterThan($make(3.0, 100)->popularityScore())
            ->and($make(null, null)->popularityScore())->toBeGreaterThan(0);
    });
});
