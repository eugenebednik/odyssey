<?php

namespace App\Domain;

/** Clock times as the visitor reads them. Everywhere else a time is a 24-hour "HH:mm" string. */
final class ClockFormat
{
    /** "14:05" stays as is in 24-hour format, or becomes "2:05 PM". */
    public static function time(string $time, string $format): string
    {
        if ($format !== '12h') {
            return $time;
        }

        $hour = (int) substr($time, 0, 2) % 24;

        return sprintf('%d:%s %s', $hour % 12 === 0 ? 12 : $hour % 12, substr($time, 3, 2), $hour < 12 ? 'AM' : 'PM');
    }

    /**
     * Rewrites the "HH:mm" times inside a sentence. One that already says AM or PM is left
     * alone: its other times may be 12-hour ones too ("10:30–11:30 PM").
     */
    public static function sentence(string $text, string $format): string
    {
        if ($format !== '12h' || preg_match('/\d\s*[ap]\.?m\b/iu', $text)) {
            return $text;
        }

        return preg_replace_callback(
            '/(?<![\d:])(?:(?:[01]\d|2[0-3]):[0-5]\d|24:00)(?![\d:])/u',
            fn (array $match) => self::time($match[0], $format),
            $text,
        ) ?? $text;
    }
}
