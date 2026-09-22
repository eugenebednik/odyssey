<?php

namespace App\Domain;

/**
 * Decides whether a "try this" suggestion from the LLM can be shown.
 *
 * A model's say-so is not enough for something travellers will rely on. An item
 * survives only if the venue's own text (reviews, review summary, editorial line)
 * actually mentions it — or, for genuinely famous venues, as clearly-labelled
 * common knowledge. Everything else is dropped.
 */
final class Grounding
{
    public const FROM_REVIEWS = 'reviews';

    public const WELL_KNOWN = 'well_known';

    // Words that carry no evidence on their own.
    private const FILLER = ['with', 'and', 'the', 'their', 'from', 'house', 'special', 'famous', 'fresh', 'homemade', 'style', 'plate', 'menu'];

    private const ACCENTS = [
        'à' => 'a', 'á' => 'a', 'â' => 'a', 'ã' => 'a', 'ä' => 'a', 'å' => 'a', 'æ' => 'ae', 'ç' => 'c',
        'è' => 'e', 'é' => 'e', 'ê' => 'e', 'ë' => 'e', 'ì' => 'i', 'í' => 'i', 'î' => 'i', 'ï' => 'i',
        'ñ' => 'n', 'ò' => 'o', 'ó' => 'o', 'ô' => 'o', 'õ' => 'o', 'ö' => 'o', 'ø' => 'o', 'œ' => 'oe',
        'ù' => 'u', 'ú' => 'u', 'û' => 'u', 'ü' => 'u', 'ý' => 'y', 'ÿ' => 'y', 'ß' => 'ss',
    ];

    /**
     * @param  list<string>  $items  suggestions from the model
     * @param  list<string>  $evidence  everything we know the venue's visitors / Google said
     * @return list<array{name: string, source: string}>
     */
    public static function filter(array $items, array $evidence, bool $venueIsFamous): array
    {
        $corpus = self::normalise(implode(' ', $evidence));
        $kept = [];

        foreach ($items as $item) {
            if (self::mentioned($item, $corpus)) {
                $kept[] = ['name' => $item, 'source' => self::FROM_REVIEWS];
            } elseif ($venueIsFamous) {
                $kept[] = ['name' => $item, 'source' => self::WELL_KNOWN];
            }
        }

        return $kept;
    }

    /** Every meaningful word of the item (or all but one, for long names) must appear in the evidence. */
    public static function mentioned(string $item, string $normalisedCorpus): bool
    {
        $words = array_values(array_filter(
            explode(' ', self::normalise($item)),
            fn (string $word) => mb_strlen($word) >= 3 && ! in_array($word, self::FILLER, true),
        ));

        if ($words === [] || $normalisedCorpus === '') {
            return false;
        }

        $found = count(array_filter($words, fn (string $word) => str_contains($normalisedCorpus, self::stem($word))));

        return $found >= max(1, count($words) - (count($words) >= 4 ? 1 : 0));
    }

    public static function normalise(string $text): string
    {
        // An explicit map rather than iconv/intl: identical on every platform and image.
        $folded = strtr(mb_strtolower($text), self::ACCENTS);

        return trim((string) preg_replace('/[^a-z0-9]+/', ' ', $folded));
    }

    /** Crude plural folding so "tacos" finds "taco" and "pastries" finds "pastr(y)". */
    private static function stem(string $word): string
    {
        return match (true) {
            mb_strlen($word) > 5 && str_ends_with($word, 'ies') => substr($word, 0, -3),
            mb_strlen($word) > 4 && str_ends_with($word, 'es') => substr($word, 0, -2),
            mb_strlen($word) > 3 && str_ends_with($word, 's') => substr($word, 0, -1),
            default => $word,
        };
    }
}
