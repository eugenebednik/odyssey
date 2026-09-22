<?php

namespace App\Contracts;

use App\Domain\DayAdvice;
use App\Domain\LocalDateTime;

interface DayPlanner
{
    public function name(): string;

    /**
     * Judgement calls for a day plan: how long each stop deserves, a sensible order,
     * and the copy. The route itself is verified and, if needed, corrected by
     * RouteOptimizer — the model never gets the last word on geometry.
     *
     * @param  list<array<string, mixed>>  $stops  facts per stop, each with an "id"
     * @param  list<list<int>>  $minutes  travel-time matrix (index 0 = the traveller's start)
     */
    public function adviseDay(array $stops, array $minutes, LocalDateTime $at, string $mode, ?string $locationLabel): DayAdvice;
}
