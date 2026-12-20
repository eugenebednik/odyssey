<?php

namespace App\Domain;

/**
 * The slug in a shared plan's link, /p/{id}.
 *
 * Same alphabet as a trip code, so nothing in it can be misread aloud. Ten characters rather
 * than eight: a plan link is made without an account and lives a month, so there will be more of
 * them than trips, and 30^10 (about 5.9 x 10^14) keeps guessing pointless.
 */
final class PlanCode
{
    public const LENGTH = 10;

    public static function generate(): string
    {
        $limit = strlen(TripCode::ALPHABET) - 1;
        $code = '';

        for ($i = 0; $i < self::LENGTH; $i++) {
            $code .= TripCode::ALPHABET[random_int(0, $limit)];
        }

        return $code;
    }

    public static function looksValid(string $code): bool
    {
        return (bool) preg_match('/^['.TripCode::ALPHABET.']{'.self::LENGTH.'}$/D', $code);
    }

    public static function shareUrl(string $webUrl, string $code): string
    {
        return rtrim($webUrl, '/').'/p/'.$code;
    }
}
