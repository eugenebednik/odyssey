<?php

namespace App\Domain;

final readonly class Curation
{
    /** @param list<array{id: string, kind: string|null, blurb: string, knownFor: string|null, tryThis: list<string>}> $picks ordered best first */
    public function __construct(
        public string $summary,
        public array $picks,
    ) {}

    /**
     * Build from untrusted LLM output. Only ids we actually offered survive, so
     * the model cannot invent venues; text is length-capped.
     *
     * @param  array<string, mixed>  $data
     * @param  list<string>  $knownIds
     */
    public static function fromUntrusted(array $data, array $knownIds, int $limit): ?self
    {
        $known = array_flip($knownIds);
        $picks = [];

        foreach ((array) ($data['picks'] ?? []) as $pick) {
            $id = is_array($pick) ? ($pick['id'] ?? null) : null;
            if (! is_string($id) || ! isset($known[$id]) || isset($picks[$id])) {
                continue;
            }

            // "Italian · €€" is "Italian": the price level is a fact of its own, and which currency it is nobody said.
            $kind = is_string($pick['kind'] ?? null) ? trim((string) preg_replace('/[\s·,|(\-–]*\p{Sc}+\)?\s*$/u', '', $pick['kind'])) : '';
            $blurb = is_string($pick['blurb'] ?? null) ? trim($pick['blurb']) : '';
            $knownFor = is_string($pick['knownFor'] ?? null) ? trim($pick['knownFor']) : '';

            $picks[$id] = [
                'id' => $id,
                'kind' => $kind !== '' ? mb_substr($kind, 0, 60) : null,
                'blurb' => mb_substr($blurb, 0, 240),
                'knownFor' => $knownFor !== '' ? mb_substr($knownFor, 0, 120) : null,
                'tryThis' => self::shortList($pick['tryThis'] ?? []),
            ];
        }

        if ($picks === []) {
            return null;
        }

        $summary = is_string($data['summary'] ?? null) ? mb_substr(trim($data['summary']), 0, 400) : '';

        return new self($summary, array_slice(array_values($picks), 0, $limit));
    }

    /**
     * At most three short, distinct items.
     *
     * @return list<string>
     */
    public static function shortList(mixed $items): array
    {
        $clean = [];
        foreach (is_array($items) ? $items : [] as $item) {
            $text = is_string($item) ? trim($item) : '';
            if ($text !== '') {
                $clean[mb_strtolower($text)] ??= mb_substr($text, 0, 80); // first spelling wins
            }
        }

        return array_slice(array_values($clean), 0, 3);
    }
}
