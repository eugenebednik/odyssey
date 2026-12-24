<?php

namespace App\Services;

use App\Contracts\DayPlanner;
use App\Contracts\RoutePlanner;
use App\Domain\ClockFormat;
use App\Domain\Coordinates;
use App\Domain\DayAdvice;
use App\Domain\LocalDateTime;
use App\Domain\RouteOptimizer;
use App\Exceptions\UpstreamException;
use App\Integrations\Mock\EstimatedTravel;
use App\Integrations\Mock\HeuristicLlm;
use Illuminate\Support\Facades\Log;
use Throwable;

/**
 * "Plan my day": a round trip through the chosen venues.
 *
 * The LLM supplies judgement (how long each stop deserves, notes, a proposed
 * order); real travel times come from the routing provider; RouteOptimizer has
 * the last word on the order, so the loop is never worse than the true optimum.
 *
 * A day somebody changed by hand is theirs: it keeps their order and their stays,
 * and only the times are worked out again.
 *
 * Travel times and finished routes are kept in the ResponseCache, so that a day can
 * be changed without asking for the same roads again. Nothing is kept in this object.
 */
class DayPlanService
{
    // The model's order is kept when it is within this many minutes of the optimum.
    private const ORDER_TOLERANCE_MINUTES = 5;

    // Shorter waits than this are not worth a warning.
    private const LONG_WAIT_MINUTES = 20;

    // Nor is a visit that is this little shorter, unless it was a short one anyway.
    private const SMALL_CUT_MINUTES = 10;

    // Somewhere to sit down for lunch or dinner, unless the model knows better.
    private const MEAL = '/restaurant|steak|grill|bistro|trattoria|tasting|dinner|diner/i';

    private const DEFAULT_DWELL = [
        '/museum|gallery|exhib|zoo|aquarium|castle|palace/i' => 90,
        self::MEAL => 75,
        '/cafe|café|coffee|bakery|ice cream|dessert|bar\b|pub|tap/i' => 40,
        '/park|garden|trail|beach|waterfront|viewpoint|deck/i' => 50,
        '/market|food hall|shop|store|mall/i' => 40,
        '/church|cathedral|landmark|monument|memorial/i' => 35,
    ];

    public function __construct(
        private readonly DayPlanner $planner,
        private readonly RoutePlanner $router,
        private readonly HeuristicLlm $fallbackPlanner,
        private readonly EstimatedTravel $fallbackRouter,
        private readonly ResponseCache $cache,
    ) {}

    /**
     * The best day through these stops. A stop's "dwell" is the stay the person chose, if they did.
     *
     * @param  list<array{id: string, name: string, kind: ?string, location: Coordinates, windows: list<array{int, int}>|null, dwell?: ?int}>  $stops
     * @param  'walk'|'drive'  $mode
     * @return array<string, mixed> the contract's response body
     */
    public function plan(Coordinates $origin, ?string $label, LocalDateTime $at, string $mode, array $stops, string $timeFormat = '24h'): array
    {
        $points = [$origin, ...array_column($stops, 'location')];

        [$matrix, $routerName] = $this->matrix($points, $mode);
        $minutes = array_map(fn (array $row) => array_column($row, 'minutes'), $matrix);

        $facts = array_map(fn (array $stop) => [
            'id' => $stop['id'],
            'name' => $stop['name'],
            'kind' => $stop['kind'],
            'knownFor' => $stop['knownFor'] ?? null,
            'openToday' => $stop['windows'] === null ? 'unknown or always open' : array_map(
                fn (array $w) => self::clock($w[0]).'–'.self::clock($w[1]), $stop['windows'],
            ),
            'defaultDwell' => self::defaultDwell($stop),
            'defaultMeal' => preg_match(self::MEAL, $stop['kind'].' '.$stop['name']) === 1,
        ] + (isset($stop['dwell']) ? ['chosenStay' => $stop['dwell']] : []), $stops);

        [$advice, $plannerName] = $this->advice($facts, $minutes, $at, $mode, $label);

        $ids = array_column($stops, 'id');
        $dwell = array_map(fn (array $stop) => $stop['dwell'] ?? $advice->dwell[$stop['id']], $stops);
        $meals = array_map(fn (string $id) => $advice->meals[$id] ?? false, $ids);
        $windows = array_column($stops, 'windows');
        $start = $at->minuteOfDay();

        $optimum = RouteOptimizer::bestLoop($minutes, $dwell, $windows, $start, $meals);
        $proposed = array_map(fn (string $id) => array_search($id, $ids, true), $advice->order);
        $proposedCost = RouteOptimizer::cost($proposed, $minutes, $dwell, $windows, $start, $meals);

        $keepProposal = $proposedCost <= $optimum['cost'] + self::ORDER_TOLERANCE_MINUTES;
        $order = $keepProposal ? $proposed : $optimum['order'];

        $ordered = array_map(fn (int $i) => [
            ...$stops[$i], 'dwell' => $dwell[$i], 'note' => $advice->notes[$ids[$i]] ?? '',
        ], $order);
        $route = $this->route([$origin, ...array_column($ordered, 'location')], $mode);

        // Matrix indexes of the loop: the start, the stops, the start again.
        $path = [0, ...array_map(fn (int $i) => $i + 1, $order), 0];
        $legs = $route['legs'] ?? array_map(fn (int $from, int $to) => $matrix[$from][$to], array_slice($path, 0, -1), array_slice($path, 1));

        return $this->present($ordered, $legs, $route['encodedPolyline'] ?? null, $at, $mode, $timeFormat, [
            'llm' => $plannerName,
            'routing' => $routerName,
            // Only a real model's order counts as "llm"; defaults have no opinion about order.
            'orderedBy' => $keepProposal && $plannerName === $this->planner->name() && ! $this->planner instanceof HeuristicLlm ? 'llm' : 'optimizer',
        ], $advice->headline !== '' ? $advice->headline : 'A loop through your picks, ordered to keep the road time short.');
    }

    /**
     * A day somebody changed by hand: these stops in this order. No model is asked, and at most
     * one route is.
     *
     * @param  list<array{id: string, name: string, kind: ?string, location: Coordinates, windows: list<array{int, int}>|null, dwell?: ?int}>  $stops
     * @param  'walk'|'drive'  $mode
     * @return array<string, mixed> the contract's response body
     */
    public function inOrder(Coordinates $origin, LocalDateTime $at, string $mode, array $stops, string $timeFormat = '24h'): array
    {
        $points = [$origin, ...array_column($stops, 'location')];
        $route = $this->route($points, $mode);
        [$legs, $routerName] = $route !== null ? [$route['legs'], $this->router->name()] : $this->legsAlong($points, $mode);

        return $this->present(
            array_map(fn (array $stop) => [...$stop, 'dwell' => $stop['dwell'] ?? self::defaultDwell($stop), 'note' => ''], $stops),
            $legs, $route['encodedPolyline'] ?? null, $at, $mode, $timeFormat,
            ['llm' => null, 'routing' => $routerName, 'orderedBy' => 'person'], null,
        );
    }

    /**
     * @param  list<Coordinates>  $points
     * @return array{list<list<array{minutes: int, distanceMeters: int}>>, string}
     */
    private function matrix(array $points, string $mode): array
    {
        $name = $this->router->name();

        $keys = [];
        foreach ($points as $i => $from) {
            foreach ($points as $j => $to) {
                if ($i !== $j) {
                    $keys["$i-$j"] = $this->legKey($from, $to, $mode);
                }
            }
        }

        // One missing leg means a stop nobody has asked about yet: then all of them, in one call.
        $legs = $this->cache->known('travel', $keys);
        if (count($legs) < count($keys)) {
            try {
                $asked = $this->router->fullMatrix($points, $mode);
                foreach ($keys as $pair => $_) {
                    [$i, $j] = explode('-', $pair);
                    $legs[$pair] = $asked[(int) $i][(int) $j] ?? []; // [] = there is no way between them
                }
                $this->cache->keep('travel', $keys, $legs);
            } catch (Throwable $e) {
                Log::warning('Route matrix failed; estimating.', ['error' => $e instanceof UpstreamException ? $e->getMessage() : $e::class]);
                $name = $this->fallbackRouter->name();
            }
        }

        // Fill any pair the router could not connect with a straight-line estimate.
        $estimates = null;
        $matrix = [];
        foreach ($points as $i => $_) {
            foreach ($points as $j => $__) {
                $leg = $i === $j ? ['minutes' => 0, 'distanceMeters' => 0] : ($legs["$i-$j"] ?? []);
                $matrix[$i][$j] = $leg !== [] ? $leg : ($estimates ??= $this->fallbackRouter->fullMatrix($points, $mode))[$i][$j];
            }
        }

        return [$matrix, $name];
    }

    /**
     * The legs of a loop whose route did not come: those we know, and straight-line estimates for
     * the rest. Nobody is asked again, since whoever could answer just did not.
     *
     * @param  list<Coordinates>  $points
     * @return array{list<array{minutes: int, distanceMeters: int}>, string}
     */
    private function legsAlong(array $points, string $mode): array
    {
        $keys = [];
        foreach ($points as $i => $from) {
            $keys[$i] = $this->legKey($from, $points[$i + 1] ?? $points[0], $mode);
        }

        $known = array_filter($this->cache->known('travel', $keys));
        $legs = array_replace($this->fallbackRouter->loop($points, $mode)['legs'], $known);

        return [$legs, count($known) === count($keys) ? $this->router->name() : $this->fallbackRouter->name()];
    }

    /**
     * To the metre, not to the street as in a search: the answer is about these exact points.
     *
     * @return list<mixed>
     */
    private function legKey(Coordinates $from, Coordinates $to, string $mode): array
    {
        return ['leg', $this->router->name(), $mode, $from->rounded(5)->toArray(), $to->rounded(5)->toArray()];
    }

    /**
     * @param  list<array<string, mixed>>  $facts
     * @param  list<list<int>>  $minutes
     * @return array{DayAdvice, string}
     */
    private function advice(array $facts, array $minutes, LocalDateTime $at, string $mode, ?string $label): array
    {
        try {
            return [$this->planner->adviseDay($facts, $minutes, $at, $mode, $label), $this->planner->name()];
        } catch (Throwable $e) {
            Log::warning('LLM day planning failed; using defaults.', ['error' => $e instanceof UpstreamException ? $e->getMessage() : $e::class]);

            return [$this->fallbackPlanner->adviseDay($facts, $minutes, $at, $mode, $label), $this->planner->name().'+'.$this->fallbackPlanner->name()];
        }
    }

    /**
     * @param  list<Coordinates>  $orderedPoints
     * @return array{encodedPolyline: ?string, legs: list<array{minutes: int, distanceMeters: int}>}|null
     */
    private function route(array $orderedPoints, string $mode): ?array
    {
        // A route starts where the person is, so only the same start to the metre may get it back:
        // a neighbour with the same stops must not be drawn somebody else's front door.
        $key = ['loop', $this->router->name(), $mode, array_map(fn (Coordinates $c) => $c->rounded(5)->toArray(), $orderedPoints)];

        try {
            return $this->cache->remember('travel', $key, function () use ($orderedPoints, $mode): array {
                $route = $this->router->loop($orderedPoints, $mode);

                // One leg per stop plus the way home, or we do not trust it.
                return ['route' => $route !== null && count($route['legs']) === count($orderedPoints) ? $route : null];
            })['route'];
        } catch (Throwable $e) {
            Log::warning('Route geometry failed; drawing straight legs.', ['error' => $e instanceof UpstreamException ? $e->getMessage() : $e::class]);

            return null;
        }
    }

    /**
     * @param  list<array<string, mixed>>  $stops  in visiting order, each with its "dwell" and "note"
     * @param  list<array{minutes: int, distanceMeters: int}>  $legs  to each stop, and home
     * @param  array<string, ?string>  $providers
     * @return array<string, mixed>
     */
    private function present(array $stops, array $legs, ?string $polyline, LocalDateTime $at, string $mode, string $timeFormat, array $providers, ?string $headline): array
    {
        $start = $at->minuteOfDay();
        $clock = $start;
        $travelTotal = 0;
        $distanceTotal = 0;
        $waitTotal = 0;
        $timeline = [];

        foreach ($stops as $position => $stop) {
            $leg = $legs[$position];
            $visit = RouteOptimizer::visit($stop['windows'], $clock + $leg['minutes'], $stop['dwell']);

            // Nobody should stand outside the first door: set off that much later instead.
            if ($position === 0) {
                $start += $visit['wait'];
                $clock += $visit['wait'];
                $visit['wait'] = 0;
            }

            $arrive = $clock + $leg['minutes'] + $visit['wait'];
            $depart = $arrive + $visit['stay'];

            $timeline[] = [
                'id' => $stop['id'],
                'order' => $position + 1,
                'name' => $stop['name'],
                'kind' => $stop['kind'],
                'knownFor' => $stop['knownFor'] ?? null,
                'tryThis' => $stop['tryThis'] ?? [],
                'address' => $stop['address'] ?? null,
                'location' => $stop['location']->toArray(),
                'travelMinutes' => $leg['minutes'],
                'distanceMeters' => $leg['distanceMeters'],
                'arrive' => self::clock($arrive),
                'depart' => self::clock($depart),
                'waitMinutes' => $visit['wait'],
                'dwellMinutes' => $visit['stay'],
                'intendedMinutes' => $stop['dwell'],
                'note' => ClockFormat::sentence($stop['note'], $timeFormat),
                'warning' => self::warning($visit, $stop['dwell'], $arrive, $timeFormat),
            ];

            $clock = $depart;
            $travelTotal += $leg['minutes'];
            $distanceTotal += $leg['distanceMeters'];
            $waitTotal += $visit['wait'];
        }

        $home = $legs[count($stops)];
        $travelTotal += $home['minutes'];
        $distanceTotal += $home['distanceMeters'];
        $end = $clock + $home['minutes'];

        return [
            'headline' => $headline === null ? null : ClockFormat::sentence($headline, $timeFormat),
            'mode' => $mode,
            'date' => $at->date(),
            'startTime' => self::clock($start),
            'endTime' => self::clock($end),
            'endsNextDay' => $end >= 1440,
            'totalMinutes' => $end - $start,
            'travelMinutes' => $travelTotal,
            'visitMinutes' => array_sum(array_column($timeline, 'dwellMinutes')),
            'waitMinutes' => $waitTotal,
            'distanceMeters' => $distanceTotal,
            'stops' => $timeline,
            'returnLeg' => ['travelMinutes' => $home['minutes'], 'distanceMeters' => $home['distanceMeters'], 'arrive' => self::clock($end)],
            'encodedPolyline' => $polyline,
            'meta' => ['providers' => $providers],
        ];
    }

    /**
     * What to know before relying on a stop, in the visitor's time format.
     *
     * @param  array{wait: int, stay: int, closed: bool, closesAt: int|null}  $visit
     */
    private static function warning(array $visit, int $intended, int $arrive, string $timeFormat): ?string
    {
        if ($visit['closed']) {
            return 'Likely closed when you get there.';
        }

        $sentences = [];
        if ($visit['wait'] >= self::LONG_WAIT_MINUTES) {
            $sentences[] = 'Opens at '.ClockFormat::time(self::clock($arrive), $timeFormat).' — you will wait about '.DayPlanPdf::duration($visit['wait']).'.';
        }
        $lost = $intended - $visit['stay'];
        if ($visit['closesAt'] !== null && ($lost > self::SMALL_CUT_MINUTES || $lost * 4 > $intended)) {
            // Midnight is 24:00 here, as in the opening hours the visitor sees beside the plan.
            $closes = $visit['closesAt'] === 1440 ? '24:00' : self::clock($visit['closesAt']);
            $sentences[] = 'Closes at '.ClockFormat::time($closes, $timeFormat).', '.match (true) {
                ! RouteOptimizer::tooShort($visit, $intended) => 'so this visit is cut to '.DayPlanPdf::duration($visit['stay']).'.',
                $visit['wait'] > 0 => 'only '.DayPlanPdf::duration($visit['stay']).' after it opens.',
                default => 'only '.DayPlanPdf::duration($visit['stay']).' after you get there.',
            };
        }

        return $sentences === [] ? null : implode(' ', $sentences);
    }

    /** @param array<string, mixed> $stop */
    private static function defaultDwell(array $stop): int
    {
        $text = $stop['kind'].' '.$stop['name'];
        foreach (self::DEFAULT_DWELL as $pattern => $minutes) {
            if (preg_match($pattern, $text)) {
                return $minutes;
            }
        }

        return 45;
    }

    private static function clock(int $minute): string
    {
        return sprintf('%02d:%02d', intdiv($minute, 60) % 24, $minute % 60);
    }
}
