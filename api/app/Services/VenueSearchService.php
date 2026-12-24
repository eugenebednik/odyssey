<?php

namespace App\Services;

use App\Contracts\LlmProvider;
use App\Contracts\PlacesProvider;
use App\Domain\ClockFormat;
use App\Domain\Coordinates;
use App\Domain\Curation;
use App\Domain\Grounding;
use App\Domain\HoursResult;
use App\Domain\LocalDateTime;
use App\Domain\OpeningHours;
use App\Domain\Place;
use App\Domain\Radius;
use App\Exceptions\UpstreamException;
use App\Integrations\Mock\HeuristicLlm;
use Illuminate\Support\Facades\Log;
use Illuminate\Support\Str;
use Throwable;

/**
 * prompt → LLM plan → Google Places facts → LLM curation → venues.
 *
 * The expensive part (LLM + Places) is cached per normalised request. Distances
 * and opening status are always computed fresh for the caller's exact position
 * and time, so cached results never show stale "open now" information. Sentences are
 * cached with 24-hour times and put in the caller's time format on the way out, so
 * both formats share one answer.
 */
class VenueSearchService
{
    /** @param array<string, mixed> $settings config('odyssey.search') + cache key settings */
    public function __construct(
        private readonly LlmProvider $llm,
        private readonly PlacesProvider $places,
        private readonly HeuristicLlm $fallback,
        private readonly ResponseCache $cache,
        private readonly array $settings,
    ) {}

    /**
     * @param  Coordinates  $center  middle of the search area (the "radar")
     * @param  Coordinates  $traveller  where the person is; distances and walking times start here
     * @param  '12h'|'24h'  $timeFormat  for the times inside sentences
     * @return array<string, mixed> the contract's response body
     */
    public function search(Coordinates $center, Coordinates $traveller, ?string $label, LocalDateTime $at, Radius $radius, string $query, int $limit, string $timeFormat = '24h'): array
    {
        $radiusMeters = $radius->meters();
        $bucket = max(1, (int) $this->settings['time_bucket_minutes']);

        $result = $this->cache->remember('search', [
            'q' => Str::lower(Str::squish($query)),
            'at' => $center->rounded((int) $this->settings['coordinate_precision'])->toArray(),
            'r' => $radiusMeters,
            'n' => $limit,
            'date' => $at->date(),
            'slot' => intdiv($at->minuteOfDay(), $bucket),
            'via' => [$this->llm->name(), $this->places->name()],
        ], fn () => $this->run($center, $label, $at, $radiusMeters, $query, $limit),
            // A degraded answer (LLM fell back) should not be pinned for 15 minutes.
            fn (array $value) => ! $value['degraded']);

        return $this->present($result, $traveller, $at, $radiusMeters, $timeFormat);
    }

    /** @return array<string, mixed> cacheable, time-independent pipeline output */
    private function run(Coordinates $origin, ?string $label, LocalDateTime $at, int $radiusMeters, string $query, int $limit): array
    {
        $degraded = false;
        $llmName = $this->llm->name();

        try {
            $plan = $this->llm->plan($query, $at, $label);
        } catch (Throwable $e) {
            Log::warning('LLM planning failed; using heuristic plan.', ['error' => self::describe($e)]);
            $plan = $this->fallback->plan($query, $at, $label);
            $degraded = true;
        }

        $found = $this->places->searchMany(
            $plan->searches, $origin, $radiusMeters, (int) $this->settings['candidates_per_search'],
        );

        // Keep what is inside the radar. Chains and kiosks show up several times
        // under one name ("Farmer's Fridge" ×3): list the nearest branch only.
        usort($found, fn (Place $a, Place $b) => $origin->distanceTo($a->location) <=> $origin->distanceTo($b->location));

        /** @var array<string, Place> $inRange */
        $inRange = [];
        $names = [];
        foreach ($found as $place) {
            $name = Str::lower(Str::squish($place->name));
            if (isset($inRange[$place->id]) || isset($names[$name]) || $origin->distanceTo($place->location) > $radiusMeters) {
                continue;
            }
            $inRange[$place->id] = $place;
            $names[$name] = true;
        }

        if ($inRange === []) {
            return [
                'plan' => $plan->toArray(),
                'summary' => 'Nothing matching within this radius right now — try widening it or rephrasing.',
                'picks' => [],
                'candidatesChecked' => count($found),
                'llm' => $llmName,
                'degraded' => $degraded,
            ];
        }

        $candidates = $this->candidates($inRange, $origin, $at);

        try {
            $curation = $this->llm->curate($query, $plan, $at, $label, $candidates, $limit);
        } catch (Throwable $e) {
            Log::warning('LLM curation failed; using heuristic ranking.', ['error' => self::describe($e)]);
            $curation = $this->fallback->curate($query, $plan, $at, $label, $candidates, $limit);
            $degraded = true;
        }

        if ($degraded && $llmName !== $this->fallback->name()) {
            $llmName .= '+'.$this->fallback->name();
        }

        return [
            'plan' => $plan->toArray(),
            'summary' => $curation->summary,
            'picks' => $this->picks($curation, $inRange),
            'candidatesChecked' => count($inRange),
            'llm' => $llmName,
            'degraded' => $degraded,
        ];
    }

    /**
     * Compact, fact-only view of the candidates for the LLM.
     *
     * @param  array<string, Place>  $places
     * @return list<array<string, mixed>>
     */
    private function candidates(array $places, Coordinates $origin, LocalDateTime $at): array
    {
        $candidates = [];
        foreach ($places as $place) {
            $hours = $this->hours($place, $at);

            $candidates[] = [
                'id' => $place->id,
                'name' => $place->name,
                'kind' => $place->kind,
                'types' => array_slice($place->types, 0, 4),
                'rating' => $place->rating,
                'ratingCount' => $place->ratingCount,
                'priceLevel' => $place->priceLevel,
                'distanceMeters' => (int) round($origin->distanceTo($place->location)),
                'status' => $hours->status,
                'hours' => $hours->statusText,
                'about' => $place->editorialSummary,
                'reviewSummary' => $place->reviewSummary,
                'reviews' => $place->reviews,
                'statusRank' => $hours->rank(),
                'score' => round($place->popularityScore(), 2),
            ];
        }

        usort($candidates, fn (array $a, array $b) => [$a['statusRank'], -$a['score']] <=> [$b['statusRank'], -$b['score']]);

        $candidates = array_slice($candidates, 0, (int) $this->settings['max_candidates_for_llm']);

        // Review text is bulky: only the front-runners carry it to the model.
        foreach ($candidates as $i => $candidate) {
            if ($i >= (int) ($this->settings['review_candidates'] ?? 12)) {
                unset($candidates[$i]['reviews']);
            }
        }

        return $candidates;
    }

    /**
     * @param  array<string, Place>  $places
     * @return list<array<string, mixed>>
     */
    private function picks(Curation $curation, array $places): array
    {
        $picks = [];
        foreach ($curation->picks as $pick) {
            $place = $places[$pick['id']] ?? null;
            if ($place === null) {
                continue;
            }

            $blurb = $pick['blurb'] !== '' ? $pick['blurb'] : (string) $place->editorialSummary;

            $picks[] = [
                'place' => $place->toArray(),
                'kind' => $pick['kind'] ?? $place->kind ?? 'Place',
                'blurb' => $blurb,
                'knownFor' => self::knownFor($pick['knownFor'] ?? null, $place->editorialSummary, $blurb),
                // Shown only when the venue's own text backs it up (or it is famous): see Grounding.
                'tryThis' => Grounding::filter(
                    $pick['tryThis'] ?? [],
                    [...$place->reviews, (string) $place->reviewSummary, (string) $place->editorialSummary],
                    ($place->ratingCount ?? 0) >= (int) ($this->settings['famous_rating_count'] ?? 3000),
                ),
            ];
        }

        return $picks;
    }

    /**
     * @param  array<string, mixed>  $result
     * @return array<string, mixed>
     */
    private function present(array $result, Coordinates $origin, LocalDateTime $at, int $radiusMeters, string $timeFormat): array
    {
        $venues = [];
        foreach ($result['picks'] as $pick) {
            $place = Place::fromArray($pick['place']);
            $distance = (int) round($origin->distanceTo($place->location));

            $venues[] = [
                'id' => $place->id,
                'name' => $place->name,
                'kind' => $pick['kind'],
                'blurb' => ClockFormat::sentence($pick['blurb'], $timeFormat),
                'knownFor' => $pick['knownFor'] ?? null,
                'tryThis' => $pick['tryThis'] ?? [],
                'location' => $place->location->toArray(),
                'address' => $place->address,
                'distanceMeters' => $distance,
                'walkMinutes' => max(1, (int) round($distance / (float) $this->settings['walk_meters_per_minute'])),
                'rating' => $place->rating,
                'ratingCount' => $place->ratingCount,
                'priceLevel' => $place->priceLevel,
                // The other days too, so that a new date or time needs no new search.
                'hours' => $this->hours($place, $at)->toArray() + [
                    'week' => OpeningHours::week($place->regularPeriods, $place->currentPeriods, $at),
                    'usual' => OpeningHours::usual($place->regularPeriods),
                ],
                'googleMapsUrl' => $place->googleMapsUrl,
                'websiteUrl' => $place->websiteUrl,
            ];
        }

        // Keep the curated order, but closed venues always go last.
        $closed = fn (array $venue) => $venue['hours']['status'] === HoursResult::CLOSED ? 1 : 0;
        $ordered = collect($venues)->values()
            ->sortBy(fn (array $venue, int $index) => [$closed($venue), $index])
            ->values()->all();

        $plan = $result['plan'];

        return [
            'intent' => ['key' => $plan['intentKey'], 'label' => $plan['intentLabel']],
            'summary' => ClockFormat::sentence($result['summary'], $timeFormat),
            'venues' => $ordered,
            'meta' => [
                'radiusMeters' => $radiusMeters,
                'candidatesChecked' => $result['candidatesChecked'],
                'providers' => ['llm' => $result['llm'], 'places' => $this->places->name()],
            ],
        ];
    }

    /**
     * What the place is known for: the model's phrase when it gave one, otherwise the first
     * clause of Google's editorial line. Dropped when it would only echo the blurb — which is
     * what happens when that same editorial line is already doing duty as the blurb.
     */
    private static function knownFor(?string $fromLlm, ?string $editorialSummary, string $blurb): ?string
    {
        $phrase = $fromLlm ?: self::firstClause($editorialSummary);

        return $phrase !== null && ! self::echoes($phrase, $blurb) ? $phrase : null;
    }

    private static function firstClause(?string $text): ?string
    {
        $text = trim((string) $text);
        if ($text === '') {
            return null;
        }

        $first = preg_split('/(?<=[.!?])\s+/u', $text)[0] ?? $text;

        return rtrim(mb_strlen($first) > 120 ? mb_substr($first, 0, 117).'…' : $first, '.') ?: null;
    }

    /** True when the two say the same thing, ignoring case, punctuation and spacing. */
    private static function echoes(string $phrase, string $blurb): bool
    {
        $flatten = fn (string $text) => Grounding::normalise($text);
        [$a, $b] = [$flatten($phrase), $flatten($blurb)];

        return $a !== '' && $b !== '' && (str_starts_with($b, $a) || str_contains($a, $b));
    }

    /** Log-safe: our own upstream messages are vetted, anything else might echo user input. */
    private static function describe(Throwable $e): string
    {
        return $e instanceof UpstreamException ? $e->getMessage() : $e::class;
    }

    private function hours(Place $place, LocalDateTime $at): HoursResult
    {
        return OpeningHours::evaluate(
            $place->regularPeriods, $place->currentPeriods, $at, (int) $this->settings['closing_soon_minutes'],
        );
    }
}
