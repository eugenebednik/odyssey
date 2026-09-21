<?php

namespace App\Contracts;

use App\Domain\Curation;
use App\Domain\LocalDateTime;
use App\Domain\SearchPlan;

interface LlmProvider
{
    public function name(): string;

    /** Turn the traveller's free text into an intent plus concrete place searches. */
    public function plan(string $query, LocalDateTime $at, ?string $locationLabel): SearchPlan;

    /**
     * Rank fact-checked candidates and write the copy.
     *
     * @param  list<array<string, mixed>>  $candidates  compact venue facts, each with an "id"
     */
    public function curate(string $query, SearchPlan $plan, LocalDateTime $at, ?string $locationLabel, array $candidates, int $limit): Curation;
}
