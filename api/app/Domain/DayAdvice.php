<?php

namespace App\Domain;

final readonly class DayAdvice
{
    public const MIN_DWELL = 10;

    public const MAX_DWELL = 240;

    /**
     * @param  list<string>  $order  stop ids in the proposed visiting order
     * @param  array<string, int>  $dwell  minutes per stop id
     * @param  array<string, string>  $notes  one line per stop id
     */
    public function __construct(
        public string $headline,
        public array $order,
        public array $dwell,
        public array $notes,
    ) {}

    /**
     * Build from untrusted LLM output. Unknown or repeated ids are dropped, missing
     * ones are appended with a default, and every number and string is clamped.
     *
     * @param  array<string, mixed>  $data
     * @param  array<string, int>  $defaultDwell  per known stop id
     */
    public static function fromUntrusted(array $data, array $defaultDwell): self
    {
        $order = [];
        $dwell = [];
        $notes = [];

        foreach ((array) ($data['stops'] ?? []) as $stop) {
            $id = is_array($stop) ? ($stop['id'] ?? null) : null;
            if (! is_string($id) || ! isset($defaultDwell[$id]) || isset($dwell[$id])) {
                continue;
            }

            $minutes = is_numeric($stop['dwellMinutes'] ?? null) ? (int) $stop['dwellMinutes'] : $defaultDwell[$id];
            $order[] = $id;
            $dwell[$id] = max(self::MIN_DWELL, min(self::MAX_DWELL, $minutes));
            $notes[$id] = is_string($stop['note'] ?? null) ? mb_substr(trim($stop['note']), 0, 200) : '';
        }

        foreach ($defaultDwell as $id => $minutes) {
            if (! isset($dwell[$id])) {
                $order[] = $id;
                $dwell[$id] = $minutes;
                $notes[$id] = '';
            }
        }

        $headline = is_string($data['headline'] ?? null) ? mb_substr(trim($data['headline']), 0, 200) : '';

        return new self($headline, $order, $dwell, $notes);
    }
}
