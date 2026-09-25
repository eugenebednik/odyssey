<?php

namespace App\Domain;

/**
 * The slug in a share link.
 *
 * The link is the only thing protecting a trip: anyone holding it can open the trip and see
 * where its members are. So the code has to be unguessable rather than merely unique — eight
 * characters from a 30-letter alphabet is about 6.5 x 10^11 codes, which makes hunting for a
 * live trip pointless even at a silly request rate.
 *
 * The alphabet drops both halves of each look-alike pair — 0 and O, 1 and I and L — rather than
 * keeping one and folding the other onto it. That way a misread character is never a valid code
 * for a different trip, so there is nothing to guess at when someone reads one down the phone.
 * U is dropped as well, so no code can spell an unfortunate word.
 */
final class TripCode
{
    public const ALPHABET = '23456789ABCDEFGHJKMNPQRSTVWXYZ';

    public const LENGTH = 8;

    public static function generate(): string
    {
        $limit = strlen(self::ALPHABET) - 1;
        $code = '';

        for ($i = 0; $i < self::LENGTH; $i++) {
            // random_int, not rand(): a predictable code is a readable trip.
            $code .= self::ALPHABET[random_int(0, $limit)];
        }

        return $code;
    }

    /**
     * Accept what a person actually types: any case, and the spaces or dashes they add to make
     * eight characters readable. Anything still outside the alphabet is a typo we cannot fix,
     * so it simply fails to match a trip.
     */
    public static function normalise(string $input): string
    {
        return (string) preg_replace('/[^'.self::ALPHABET.']/', '', strtoupper(trim($input)));
    }

    public static function looksValid(string $code): bool
    {
        return (bool) preg_match('/^['.self::ALPHABET.']{'.self::LENGTH.'}$/D', $code);
    }

    /**
     * A share link points at the web app, which is where a tapped link should land. The origin
     * is passed in rather than read from config, because this namespace stays framework-free.
     */
    public static function shareUrl(string $webUrl, string $code): string
    {
        return rtrim($webUrl, '/').'/t/'.$code;
    }
}
