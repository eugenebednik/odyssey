<?php

namespace App\Domain;

use InvalidArgumentException;

/**
 * Wall-clock time at the searched location ("2026-09-20T14:20"). Deliberately
 * timezone-free: opening hours are published in the venue's local time too.
 */
final readonly class LocalDateTime
{
    public const PATTERN = '/^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/D';

    private function __construct(
        public int $year,
        public int $month,
        public int $day,
        public int $hour,
        public int $minute,
    ) {}

    public static function parse(string $value): self
    {
        if (! preg_match(self::PATTERN, $value, $m)) {
            throw new InvalidArgumentException('Expected YYYY-MM-DDTHH:mm.');
        }

        [$year, $month, $day, $hour, $minute] = array_map('intval', array_slice($m, 1));

        if (! checkdate($month, $day, $year) || $hour > 23 || $minute > 59) {
            throw new InvalidArgumentException('Not a real date or time.');
        }

        return new self($year, $month, $day, $hour, $minute);
    }

    public static function isValid(string $value): bool
    {
        try {
            self::parse($value);

            return true;
        } catch (InvalidArgumentException) {
            return false;
        }
    }

    /** 0 = Sunday … 6 = Saturday (matches Google Places). */
    public function dayOfWeek(): int
    {
        return (int) gmdate('w', gmmktime(12, 0, 0, $this->month, $this->day, $this->year));
    }

    public function minuteOfDay(): int
    {
        return $this->hour * 60 + $this->minute;
    }

    /** Comparable calendar date, e.g. 20260920. */
    public function dateKey(): int
    {
        return $this->year * 10_000 + $this->month * 100 + $this->day;
    }

    /** Days since 1970-01-01: dates that can be counted on from. */
    public function dayNumber(): int
    {
        return (int) floor(gmmktime(12, 0, 0, $this->month, $this->day, $this->year) / 86_400);
    }

    public function date(): string
    {
        return sprintf('%04d-%02d-%02d', $this->year, $this->month, $this->day);
    }

    public function time(): string
    {
        return sprintf('%02d:%02d', $this->hour, $this->minute);
    }

    public function partOfDay(): string
    {
        return match (true) {
            $this->hour < 5 => 'night',
            $this->hour < 12 => 'morning',
            $this->hour < 17 => 'afternoon',
            $this->hour < 21 => 'evening',
            default => 'night',
        };
    }

    public function weekdayName(): string
    {
        return ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'][$this->dayOfWeek()];
    }

    public function __toString(): string
    {
        return $this->date().'T'.$this->time();
    }
}
