<?php

namespace App\Integrations\Llm;

use App\Contracts\DayPlanner;
use App\Contracts\LlmProvider;
use App\Domain\Curation;
use App\Domain\DayAdvice;
use App\Domain\LocalDateTime;
use App\Domain\SearchPlan;
use App\Exceptions\UpstreamException;

/**
 * Shared behaviour for hosted LLMs: same prompts, same schemas, and the same
 * distrust of whatever comes back. Subclasses only know how to call their API.
 */
abstract class StructuredLlm implements DayPlanner, LlmProvider
{
    public function __construct(protected readonly int $maxSearches) {}

    /**
     * Ask the model for JSON matching the schema.
     *
     * @param  array<string, mixed>  $schema  JSON Schema (see Prompts)
     * @return array<string, mixed>
     *
     * @throws UpstreamException
     */
    abstract protected function generate(string $schemaName, string $system, string $user, array $schema): array;

    public function plan(string $query, LocalDateTime $at, ?string $locationLabel): SearchPlan
    {
        $data = $this->generate(
            'search_plan',
            Prompts::planSystem($this->maxSearches),
            Prompts::planUser($query, $at, $locationLabel),
            Prompts::planSchema(),
        );

        return SearchPlan::fromUntrusted($data, $this->maxSearches)
            ?? throw new UpstreamException($this->name(), 'Plan contained no usable searches.');
    }

    public function curate(string $query, SearchPlan $plan, LocalDateTime $at, ?string $locationLabel, array $candidates, int $limit): Curation
    {
        // Ranking hints are for the heuristic fallback; the model gets facts only.
        $facts = array_map(fn (array $c) => array_diff_key($c, ['statusRank' => 1, 'score' => 1]), $candidates);

        $data = $this->generate(
            'curation',
            Prompts::curateSystem($limit),
            Prompts::curateUser($query, $plan, $at, $locationLabel, $facts),
            Prompts::curateSchema(),
        );

        return Curation::fromUntrusted($data, array_column($candidates, 'id'), $limit)
            ?? throw new UpstreamException($this->name(), 'Curation contained no known venues.');
    }

    public function adviseDay(array $stops, array $minutes, LocalDateTime $at, string $mode, ?string $locationLabel): DayAdvice
    {
        $data = $this->generate(
            'day_plan',
            Prompts::daySystem(),
            Prompts::dayUser(array_map(fn (array $s) => array_diff_key($s, ['defaultDwell' => 1, 'defaultMeal' => 1]), $stops), $minutes, $at, $mode, $locationLabel),
            Prompts::daySchema(),
        );

        return DayAdvice::fromUntrusted($data, array_column($stops, 'defaultDwell', 'id'), array_column($stops, 'defaultMeal', 'id'));
    }
}
