<?php

namespace App\Domain;

final readonly class DayAdvice
{
    // Also the shortest stay a person can ask for, so that advice can be sent back as a choice.
    public const MIN_DWELL = 15;

    public const MAX_DWELL = 240;

    /**
     * @param  list<string>  $order  stop ids in the proposed visiting order
     * @param  array<string, int>  $dwell  minutes per stop id
     * @param  array<string, string>  $notes  one line per stop id
     * @param  array<string, bool>  $meals  per stop id: is this where lunch or dinner is?
     */
    public function __construct(
        public string $headline,
        public array $order,
        public array $dwell,
        public array $notes,
        public array $meals = [],
    ) {}

    /**
     * Build from untrusted LLM output. Unknown or repeated ids are dropped, missing
     * ones are appended with a default, and every number and string is clamped.
     *
     * @param  array<string, mixed>  $data
     * @param  array<string, int>  $defaultDwell  per known stop id
     * @param  array<string, bool>  $defaultMeals  per known stop id; left out = not a meal
     */
    public static function fromUntrusted(array $data, array $defaultDwell, array $defaultMeals = []): self
    {
        $order = [];
        $dwell = [];
        $notes = [];
        $meals = [];

        foreach ((array) ($data['stops'] ?? []) as $stop) {
            $id = is_array($stop) ? ($stop['id'] ?? null) : null;
            if (! is_string($id) || ! isset($defaultDwell[$id]) || isset($dwell[$id])) {
                continue;
            }

            $minutes = is_numeric($stop['dwellMinutes'] ?? null) ? (int) $stop['dwellMinutes'] : $defaultDwell[$id];
            $order[] = $id;
            $dwell[$id] = max(self::MIN_DWELL, min(self::MAX_DWELL, $minutes));
            $notes[$id] = is_string($stop['note'] ?? null) ? mb_substr(trim($stop['note']), 0, 200) : '';
            $meals[$id] = is_bool($stop['meal'] ?? null) ? $stop['meal'] : ($defaultMeals[$id] ?? false);
        }

        foreach ($defaultDwell as $id => $minutes) {
            if (! isset($dwell[$id])) {
                $order[] = $id;
                $dwell[$id] = $minutes;
                $notes[$id] = '';
                $meals[$id] = $defaultMeals[$id] ?? false;
            }
        }

        $headline = is_string($data['headline'] ?? null) ? mb_substr(trim($data['headline']), 0, 200) : '';

        return new self($headline, $order, $dwell, $notes, $meals);
    }
}
