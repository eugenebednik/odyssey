<?php

namespace App\Domain;

final readonly class SearchPlan
{
    public const INTENTS = ['cycling', 'museums', 'eating', 'exploring', 'other'];

    /** @param list<string> $searches text queries for the places provider */
    public function __construct(
        public string $intentKey,
        public string $intentLabel,
        public array $searches,
    ) {}

    /**
     * Build from untrusted LLM output: clamp everything to the contract.
     *
     * @param  array<string, mixed>  $data
     */
    public static function fromUntrusted(array $data, int $maxSearches): ?self
    {
        $searches = [];
        foreach ((array) ($data['searches'] ?? []) as $search) {
            if (is_string($search) && trim($search) !== '') {
                $searches[] = mb_substr(trim($search), 0, 80);
            }
        }
        $searches = array_slice(array_values(array_unique($searches)), 0, $maxSearches);

        if ($searches === []) {
            return null;
        }

        $key = is_string($data['intentKey'] ?? null) && in_array($data['intentKey'], self::INTENTS, true)
            ? $data['intentKey']
            : 'other';

        $label = is_string($data['intentLabel'] ?? null) && trim($data['intentLabel']) !== ''
            ? mb_substr(trim($data['intentLabel']), 0, 40)
            : ucfirst($key).' · today';

        return new self($key, $label, $searches);
    }

    /** @return array<string, mixed> */
    public function toArray(): array
    {
        return ['intentKey' => $this->intentKey, 'intentLabel' => $this->intentLabel, 'searches' => $this->searches];
    }
}
