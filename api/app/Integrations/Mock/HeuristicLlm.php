<?php

namespace App\Integrations\Mock;

use App\Contracts\DayPlanner;
use App\Contracts\LlmProvider;
use App\Domain\Curation;
use App\Domain\DayAdvice;
use App\Domain\LocalDateTime;
use App\Domain\SearchPlan;

/**
 * Keyword-based stand-in for the LLM. It is the provider for keyless local
 * development and the safety net when the real LLM fails mid-request.
 */
class HeuristicLlm implements DayPlanner, LlmProvider
{
    private const INTENTS = [
        'cycling' => [
            'pattern' => '/\b(bike|bicycle|biking|cycl\w*|ride|riding)\b/iu',
            'searches' => ['bike rental', 'cycling trail', 'bike tour', 'bike cafe'],
            'label' => 'Cycling · today',
        ],
        'museums' => [
            'pattern' => '/\b(museums?|galler\w*|art|exhib\w*|histor\w*)\b/iu',
            'searches' => ['museum', 'art gallery', 'history museum'],
            'label' => 'Museums · today',
        ],
        'eating' => [
            'pattern' => '/\b(eat\w*|food|hungry|lunch|dinner|breakfast|brunch|restaurants?|drinks?|coffee|caf[eé]s?|bars?)\b/iu',
            'searches' => ['restaurant', 'cafe', 'food market'],
            'label' => 'Eating · now',
        ],
    ];

    private const EXPLORING = [
        'searches' => ['tourist attraction', 'landmark', 'park', 'viewpoint'],
        'label' => 'Exploring · today',
    ];

    public function name(): string
    {
        return 'heuristic';
    }

    public function plan(string $query, LocalDateTime $at, ?string $locationLabel): SearchPlan
    {
        foreach (self::INTENTS as $key => $intent) {
            if (preg_match($intent['pattern'], $query)) {
                return new SearchPlan($key, $intent['label'], $intent['searches']);
            }
        }

        return new SearchPlan('exploring', self::EXPLORING['label'], self::EXPLORING['searches']);
    }

    public function curate(string $query, SearchPlan $plan, LocalDateTime $at, ?string $locationLabel, array $candidates, int $limit): Curation
    {
        usort($candidates, fn (array $a, array $b) => [$a['statusRank'] ?? 9, -($a['score'] ?? 0), $a['distanceMeters'] ?? 0]
            <=> [$b['statusRank'] ?? 9, -($b['score'] ?? 0), $b['distanceMeters'] ?? 0]);

        $picks = array_map(fn (array $c) => [
            'id' => $c['id'],
            'kind' => $c['kind'] ?? null,
            'blurb' => (string) ($c['about'] ?? ''),
            'knownFor' => null,
            'tryThis' => [], // naming dishes from reviews needs a language model
        ], array_slice($candidates, 0, $limit));

        $open = count(array_filter($picks, fn (array $p) => in_array(
            collect($candidates)->firstWhere('id', $p['id'])['status'] ?? null, ['open', 'closing_soon'], true,
        )));

        $summary = sprintf(
            '%d %s for %s nearby — %s at %s.',
            count($picks),
            count($picks) === 1 ? 'place' : 'places',
            $plan->intentKey === 'other' ? 'you' : $plan->intentKey,
            $open === 0 ? 'none open' : "$open open",
            $at->time(),
        );

        return new Curation($summary, array_values($picks));
    }

    /** No opinions of its own: default visit lengths and meals, the given order, no notes. The optimiser does the rest. */
    public function adviseDay(array $stops, array $minutes, LocalDateTime $at, string $mode, ?string $locationLabel): DayAdvice
    {
        return DayAdvice::fromUntrusted([], array_column($stops, 'defaultDwell', 'id'), array_column($stops, 'defaultMeal', 'id'));
    }
}
