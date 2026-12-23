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
 */
class DayPlanService
{
    // The model's order is kept when it is within this many minutes of the optimum.
    private const ORDER_TOLERANCE_MINUTES = 5;

    // Shorter waits than this are not worth a warning.
    private const LONG_WAIT_MINUTES = 20;

    private const DEFAULT_DWELL = [
        '/museum|gallery|exhib|zoo|aquarium|castle|palace/i' => 90,
        '/restaurant|steak|grill|bistro|trattoria|tasting|dinner|diner/i' => 75,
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
    ) {}

    /**
     * @param  list<array{id: string, name: string, kind: ?string, location: Coordinates, windows: list<array{int, int}>|null}>  $stops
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
        ], $stops);

        [$advice, $plannerName] = $this->advice($facts, $minutes, $at, $mode, $label);

        $ids = array_column($stops, 'id');
        $dwell = array_map(fn (string $id) => $advice->dwell[$id], $ids);
        $windows = array_column($stops, 'windows');
        $start = $at->minuteOfDay();

        $optimum = RouteOptimizer::bestLoop($minutes, $dwell, $windows, $start);
        $proposed = array_map(fn (string $id) => array_search($id, $ids, true), $advice->order);
        $proposedCost = RouteOptimizer::cost($proposed, $minutes, $dwell, $windows, $start);

        $keepProposal = $proposedCost <= $optimum['cost'] + self::ORDER_TOLERANCE_MINUTES;
        $order = $keepProposal ? $proposed : $optimum['order'];

        $orderedPoints = [$origin, ...array_map(fn (int $i) => $stops[$i]['location'], $order)];
        $route = $this->route($orderedPoints, $mode);

        return $this->present($stops, $order, $advice, $matrix, $route, $at, $mode, $timeFormat, [
            'llm' => $plannerName,
            'routing' => $routerName,
            // Only a real model's order counts as "llm"; defaults have no opinion about order.
            'orderedBy' => $keepProposal && $plannerName === $this->planner->name() && ! $this->planner instanceof HeuristicLlm ? 'llm' : 'optimizer',
        ]);
    }

    /**
     * @param  list<Coordinates>  $points
     * @return array{list<list<array{minutes: int, distanceMeters: int}>>, string}
     */
    private function matrix(array $points, string $mode): array
    {
        $name = $this->router->name();

        try {
            $matrix = $this->router->fullMatrix($points, $mode);
        } catch (Throwable $e) {
            Log::warning('Route matrix failed; estimating.', ['error' => $e instanceof UpstreamException ? $e->getMessage() : $e::class]);
            $matrix = [];
            $name = $this->fallbackRouter->name();
        }

        // Fill any pair the router could not connect with a straight-line estimate.
        $estimates = null;
        foreach ($points as $i => $_) {
            foreach ($points as $j => $__) {
                if (! isset($matrix[$i][$j])) {
                    $estimates ??= $this->fallbackRouter->fullMatrix($points, $mode);
                    $matrix[$i][$j] = $estimates[$i][$j];
                }
            }
        }

        return [$matrix, $name];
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
        try {
            $route = $this->router->loop($orderedPoints, $mode);
        } catch (Throwable $e) {
            Log::warning('Route geometry failed; drawing straight legs.', ['error' => $e instanceof UpstreamException ? $e->getMessage() : $e::class]);
            $route = null;
        }

        // One leg per stop plus the way home, or we do not trust it.
        return $route !== null && count($route['legs']) === count($orderedPoints) ? $route : null;
    }

    /**
     * @param  list<array<string, mixed>>  $stops
     * @param  list<int>  $order
     * @param  list<list<array{minutes: int, distanceMeters: int}>>  $matrix
     * @param  array<string, mixed>|null  $route
     * @param  array<string, string>  $providers
     * @return array<string, mixed>
     */
    private function present(array $stops, array $order, DayAdvice $advice, array $matrix, ?array $route, LocalDateTime $at, string $mode, string $timeFormat, array $providers): array
    {
        $start = $at->minuteOfDay();
        $clock = $start;
        $previous = 0;
        $travelTotal = 0;
        $distanceTotal = 0;
        $waitTotal = 0;
        $timeline = [];

        foreach ($order as $position => $index) {
            $stop = $stops[$index];
            $leg = $route['legs'][$position] ?? $matrix[$previous][$index + 1];
            $visit = RouteOptimizer::visit($stop['windows'], $clock + $leg['minutes'], $advice->dwell[$stop['id']]);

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
                'note' => ClockFormat::sentence($advice->notes[$stop['id']] ?? '', $timeFormat),
                'warning' => self::warning($visit, $arrive, $timeFormat),
            ];

            $clock = $depart;
            $travelTotal += $leg['minutes'];
            $distanceTotal += $leg['distanceMeters'];
            $waitTotal += $visit['wait'];
            $previous = $index + 1;
        }

        $home = $route['legs'][count($order)] ?? $matrix[$previous][0];
        $travelTotal += $home['minutes'];
        $distanceTotal += $home['distanceMeters'];
        $end = $clock + $home['minutes'];

        return [
            'headline' => $advice->headline !== '' ? ClockFormat::sentence($advice->headline, $timeFormat) : 'A loop through your picks, ordered to keep the road time short.',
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
            'encodedPolyline' => $route['encodedPolyline'] ?? null,
            'meta' => ['providers' => $providers],
        ];
    }

    /**
     * What to know before relying on a stop, in the visitor's time format.
     *
     * @param  array{wait: int, stay: int, closed: bool, closesAt: int|null}  $visit
     */
    private static function warning(array $visit, int $arrive, string $timeFormat): ?string
    {
        if ($visit['closed']) {
            return 'Likely closed when you get there.';
        }

        $sentences = [];
        if ($visit['wait'] >= self::LONG_WAIT_MINUTES) {
            $sentences[] = 'Opens at '.ClockFormat::time(self::clock($arrive), $timeFormat).' — you will wait about '.$visit['wait'].' min.';
        }
        if ($visit['closesAt'] !== null) {
            // Midnight is 24:00 here, as in the opening hours the visitor sees beside the plan.
            $closes = $visit['closesAt'] === 1440 ? '24:00' : self::clock($visit['closesAt']);
            $sentences[] = 'Closes at '.ClockFormat::time($closes, $timeFormat).', so this visit is cut to '.$visit['stay'].' min.';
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
