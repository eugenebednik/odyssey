<?php

use App\Contracts\DayPlanner;
use App\Contracts\LlmProvider;
use App\Contracts\RoutePlanner;
use App\Domain\Coordinates;
use App\Domain\DayAdvice;
use App\Domain\LocalDateTime;
use App\Domain\OpeningHours;
use App\Exceptions\UpstreamException;
use App\Integrations\Mock\EstimatedTravel;
use App\Integrations\Mock\HeuristicLlm;
use App\Services\DayPlanPdf;
use App\Services\DayPlanService;
use App\Services\ResponseCache;
use Dompdf\Canvas;
use Dompdf\Dompdf;
use Dompdf\Frame;
use Illuminate\Cache\ArrayStore;
use Illuminate\Cache\Repository;
use Illuminate\Contracts\Cache\Factory as CacheFactory;

function planStop(string $id, float $lat, float $lng, array $overrides = []): array
{
    return array_replace_recursive([
        'id' => $id, 'name' => ucfirst($id), 'kind' => 'Museum', 'lat' => $lat, 'lng' => $lng,
        'hours' => ['status' => 'open', 'alwaysOpen' => false, 'today' => [['open' => '09:00', 'close' => '22:00']]],
    ], $overrides);
}

/** Four stops on the corners of a ~2 km square around the traveller. */
function planBody(array $overrides = []): array
{
    return array_replace([
        'origin' => ['lat' => 38.7000, 'lng' => -9.1400, 'label' => 'Lisbon'],
        'localTime' => '2026-09-20T10:00',
        'mode' => 'walk',
        'stops' => [
            planStop('north-east', 38.7090, -9.1285),
            planStop('south-west', 38.6910, -9.1515),
            planStop('north-west', 38.7090, -9.1515),
            planStop('south-east', 38.6910, -9.1285),
        ],
    ], $overrides);
}

/** A stop exactly as the clients build it: the `hours` object of a venue the search returned. */
function stopFromSearch(string $query, string $name, string $localTime): array
{
    $venue = collect(search(['query' => $query, 'localTime' => $localTime])->assertOk()->json('venues'))->firstWhere('name', $name);

    return ['id' => $venue['id'], 'name' => $venue['name'], 'kind' => $venue['kind'], 'hours' => $venue['hours'],
        'lat' => $venue['location']['lat'], 'lng' => $venue['location']['lng']];
}

/** @param list<array{string, string}> $stops [search query, venue name] */
function planFromSearch(string $localTime, array $stops, array $overrides = []): array
{
    return test()->postJson('/v1/plans', [
        'origin' => ['lat' => 38.7118, 'lng' => -9.13],
        'localTime' => $localTime,
        'mode' => 'walk',
        'stops' => array_map(fn (array $stop) => stopFromSearch($stop[0], $stop[1], $localTime), $stops),
        ...$overrides,
    ], bearer())->assertOk()->json();
}

/** The `hours` object the search sends for these Google periods at that moment. */
function hoursFor(?array $periods, string $localTime): array
{
    return OpeningHours::evaluate($periods, null, LocalDateTime::parse($localTime))->toArray();
}

function minuteOf(string $clock): int
{
    return (int) substr($clock, 0, 2) * 60 + (int) substr($clock, 3, 2);
}

/** Every time in a plan must follow from the ones before it. */
function expectTimelineToAddUp(array $plan): void
{
    $clock = minuteOf($plan['startTime']);
    foreach ($plan['stops'] as $stop) {
        $clock += $stop['travelMinutes'] + $stop['waitMinutes'];
        expect(minuteOf($stop['arrive']))->toBe($clock % 1440);
        $clock += $stop['dwellMinutes'];
        expect(minuteOf($stop['depart']))->toBe($clock % 1440);
    }
    $clock += $plan['returnLeg']['travelMinutes'];

    expect(minuteOf($plan['endTime']))->toBe($clock % 1440)
        ->and($plan['returnLeg']['arrive'])->toBe($plan['endTime'])
        ->and($plan['endsNextDay'])->toBe($clock >= 1440)
        ->and($plan['totalMinutes'])->toBe($clock - minuteOf($plan['startTime']))
        ->and($plan['travelMinutes'])->toBe(array_sum(array_column($plan['stops'], 'travelMinutes')) + $plan['returnLeg']['travelMinutes'])
        ->and($plan['visitMinutes'])->toBe(array_sum(array_column($plan['stops'], 'dwellMinutes')))
        ->and($plan['waitMinutes'])->toBe(array_sum(array_column($plan['stops'], 'waitMinutes')))
        ->and($plan['stops'][0]['waitMinutes'])->toBe(0);
}

/** Swap the day planner (the LLM side), and the router if given, and rebuild the service around them. */
function usePlanner(DayPlanner $planner, RoutePlanner $router = new EstimatedTravel): void
{
    app()->instance(DayPlanService::class, new DayPlanService($planner, $router, new HeuristicLlm, new EstimatedTravel, app(ResponseCache::class)));
}

/** Travel times that differ by direction, as real streets do. @param list<list<int>> $minutes */
function scriptedRouter(array $minutes): RoutePlanner
{
    return new class($minutes) extends EstimatedTravel
    {
        public function __construct(private array $minutes) {}

        public function fullMatrix(array $points, string $mode): array
        {
            return array_map(fn (array $row) => array_map(fn (int $m) => ['minutes' => $m, 'distanceMeters' => $m * 80], $row), $this->minutes);
        }

        public function loop(array $points, string $mode): ?array
        {
            return null;
        }
    };
}

/** A router that knows the roads, and counts how often it is asked. */
function countingRouter(): object
{
    return new class extends EstimatedTravel
    {
        public int $matrices = 0;

        /** @var list<int> how many legs each loop had */
        public array $loops = [];

        public bool $down = false;

        public function name(): string
        {
            return 'google';
        }

        public function fullMatrix(array $points, string $mode): array
        {
            $this->matrices++;
            if ($this->down) {
                throw new UpstreamException('google', 'HTTP 503');
            }

            return array_map(fn (array $row) => array_map(self::onTheRoad(...), $row), parent::fullMatrix($points, $mode));
        }

        public function loop(array $points, string $mode): ?array
        {
            $this->loops[] = count($points);
            if ($this->down) {
                throw new UpstreamException('google', 'HTTP 503');
            }

            return ['encodedPolyline' => 'line-'.count($this->loops), 'legs' => array_map(self::onTheRoad(...), parent::loop($points, $mode)['legs'])];
        }

        /** One minute more than the straight line, to tell the two apart. */
        private static function onTheRoad(array $leg): array
        {
            return $leg['minutes'] === 0 ? $leg : ['minutes' => $leg['minutes'] + 1] + $leg;
        }
    };
}

/** A planner nobody may ask. */
function silentPlanner(): DayPlanner
{
    return scriptedPlanner(fn () => throw new LogicException('The model was asked.'));
}

/** The stops of a finished day, as a client sends them back after a change by hand. */
function stopsOf(array $plan, array $sent): array
{
    $hours = array_column($sent, 'hours', 'id');

    return array_map(fn (array $stop) => [
        'id' => $stop['id'], 'name' => $stop['name'], 'kind' => $stop['kind'], 'address' => $stop['address'],
        'knownFor' => $stop['knownFor'], 'tryThis' => $stop['tryThis'], 'lat' => $stop['location']['lat'], 'lng' => $stop['location']['lng'],
        'hours' => $hours[$stop['id']], 'dwellMinutes' => $stop['intendedMinutes'],
    ], $plan['stops']);
}

function scriptedPlanner(Closure $advise): DayPlanner
{
    return new class($advise) implements DayPlanner
    {
        public function __construct(private Closure $advise) {}

        public function name(): string
        {
            return 'claude';
        }

        public function adviseDay(array $stops, array $minutes, LocalDateTime $at, string $mode, ?string $locationLabel): DayAdvice
        {
            return ($this->advise)($stops, $minutes);
        }
    };
}

it('plans a loop in the contract shape', function () {
    $response = $this->postJson('/v1/plans', planBody(), bearer())->assertOk()->assertJsonStructure([
        'headline', 'mode', 'date', 'startTime', 'endTime', 'endsNextDay', 'totalMinutes', 'travelMinutes', 'visitMinutes',
        'waitMinutes', 'distanceMeters', 'encodedPolyline',
        'stops' => [['id', 'order', 'name', 'kind', 'location' => ['lat', 'lng'], 'travelMinutes', 'distanceMeters',
            'arrive', 'depart', 'waitMinutes', 'dwellMinutes', 'intendedMinutes', 'note', 'warning']],
        'returnLeg' => ['travelMinutes', 'distanceMeters', 'arrive'],
        'meta' => ['providers' => ['llm', 'routing', 'orderedBy']],
    ]);

    $order = array_column($response->json('stops'), 'id');

    // Around the square, never across it.
    expect($order)->toBeIn([
        ['north-east', 'north-west', 'south-west', 'south-east'], ['south-east', 'south-west', 'north-west', 'north-east'],
        ['north-west', 'north-east', 'south-east', 'south-west'], ['south-west', 'south-east', 'north-east', 'north-west'],
        ['north-east', 'south-east', 'south-west', 'north-west'], ['north-west', 'south-west', 'south-east', 'north-east'],
        ['south-east', 'north-east', 'north-west', 'south-west'], ['south-west', 'north-west', 'north-east', 'south-east'],
    ])
        ->and(array_column($response->json('stops'), 'order'))->toBe([1, 2, 3, 4])
        ->and($response->json('startTime'))->toBe('10:00')
        ->and($response->json('returnLeg.arrive'))->toBe($response->json('endTime'))
        ->and($response->json('totalMinutes'))->toBe($response->json('travelMinutes') + $response->json('visitMinutes') + $response->json('waitMinutes'))
        ->and($response->json('meta.providers'))->toBe(['llm' => 'heuristic', 'routing' => 'estimate', 'orderedBy' => 'optimizer'])
        ->and($response->json('encodedPolyline'))->toBeNull();
});

it('keeps a consistent clock along the timeline', function () {
    $stops = $this->postJson('/v1/plans', planBody(), bearer())->json('stops');
    $minutes = fn (string $clock) => (int) substr($clock, 0, 2) * 60 + (int) substr($clock, 3, 2);

    $clock = 600;
    foreach ($stops as $stop) {
        expect($minutes($stop['arrive']))->toBe($clock + $stop['travelMinutes'] + $stop['waitMinutes'])
            ->and($minutes($stop['depart']))->toBe($minutes($stop['arrive']) + $stop['dwellMinutes']);
        $clock = $minutes($stop['depart']);
    }
});

it('keeps a sensible LLM order, its visit lengths and its notes', function () {
    usePlanner(scriptedPlanner(fn (array $stops) => DayAdvice::fromUntrusted(['headline' => 'Clockwise from the north-east.', 'stops' => [
        ['id' => 'north-east', 'dwellMinutes' => 100, 'note' => 'Start with the big one.'],
        ['id' => 'south-east', 'dwellMinutes' => 20, 'note' => ''],
        ['id' => 'south-west', 'dwellMinutes' => 20, 'note' => ''],
        ['id' => 'north-west', 'dwellMinutes' => 20, 'note' => ''],
    ]], array_column($stops, 'defaultDwell', 'id'))));

    $response = $this->postJson('/v1/plans', planBody(), bearer())->assertOk();

    expect(array_column($response->json('stops'), 'id'))->toBe(['north-east', 'south-east', 'south-west', 'north-west'])
        ->and($response->json('stops.0.dwellMinutes'))->toBe(100)
        ->and($response->json('stops.0.note'))->toBe('Start with the big one.')
        ->and($response->json('headline'))->toBe('Clockwise from the north-east.')
        ->and($response->json('meta.providers.orderedBy'))->toBe('llm');
});

it('overrides an LLM order that zig-zags', function () {
    usePlanner(scriptedPlanner(fn (array $stops) => DayAdvice::fromUntrusted(['headline' => 'x', 'stops' => [
        ['id' => 'north-east', 'dwellMinutes' => 30, 'note' => 'kept'],
        ['id' => 'south-west', 'dwellMinutes' => 30, 'note' => ''],
        ['id' => 'north-west', 'dwellMinutes' => 30, 'note' => ''],
        ['id' => 'south-east', 'dwellMinutes' => 30, 'note' => ''],
    ]], array_column($stops, 'defaultDwell', 'id'))));

    $response = $this->postJson('/v1/plans', planBody(), bearer())->assertOk();
    $order = array_column($response->json('stops'), 'id');

    expect($order)->not->toBe(['north-east', 'south-west', 'north-west', 'south-east'])
        ->and($response->json('meta.providers.orderedBy'))->toBe('optimizer')
        // the model's judgement about the stops themselves survives the reorder
        ->and(collect($response->json('stops'))->firstWhere('id', 'north-east')['note'])->toBe('kept');
});

it('falls back to defaults when the LLM is down', function () {
    usePlanner(scriptedPlanner(fn () => throw new UpstreamException('claude', 'HTTP 529')));

    $response = $this->postJson('/v1/plans', planBody(), bearer())->assertOk();

    expect($response->json('stops'))->toHaveCount(4)
        ->and($response->json('meta.providers.llm'))->toBe('claude+heuristic')
        ->and($response->json('meta.providers.orderedBy'))->toBe('optimizer')
        ->and($response->json('stops.0.dwellMinutes'))->toBe(90); // museum default
});

it('schedules around opening hours and warns when a stop cannot work', function () {
    $body = planBody(['stops' => [
        planStop('dinner', 38.7090, -9.1285, ['kind' => 'Restaurant', 'hours' => ['today' => [['open' => '19:00', 'close' => '23:00']]]]),
        planStop('breakfast', 38.6910, -9.1515, ['kind' => 'Cafe', 'hours' => ['today' => [['open' => '07:00', 'close' => '09:30']]]]),
        planStop('gallery', 38.7090, -9.1515),
    ]]);

    $stops = collect($this->postJson('/v1/plans', $body, bearer())->assertOk()->json('stops'))->keyBy('id');

    expect($stops['breakfast']['warning'])->toBe('Likely closed when you get there.')
        ->and($stops['dinner']['order'])->toBe(3)
        ->and($stops['dinner']['arrive'])->toBe('19:00')
        ->and($stops['dinner']['waitMinutes'])->toBeGreaterThan(60)
        ->and($stops['dinner']['warning'])->toContain('Opens at 19:00')
        ->and($stops['gallery']['warning'])->toBeNull();
});

it('takes a day of eight places with all their opening hours', function () {
    // The website sent them whole up to December 2026, and a tab can stay open for days.
    $twice = [['open' => '11:30', 'close' => '15:00'], ['open' => '17:30', 'close' => '23:00']];
    $dates = array_map(fn (int $day) => "2026-09-$day", range(20, 26));
    $hours = ['status' => 'open', 'statusText' => 'Open until 23:00', 'alwaysOpen' => false, 'today' => $twice,
        'week' => array_map(fn (string $date) => ['date' => $date, 'windows' => $twice], $dates), 'usual' => array_fill(0, 7, $twice)];
    $body = planBody(['stops' => array_map(fn (int $i) => planStop("ChIJ$i".str_repeat('x', 23), 38.70 + $i / 1000, -9.14, [
        'name' => str_repeat('n', 100), 'hours' => $hours, 'address' => str_repeat('a', 200), 'knownFor' => str_repeat('k', 160), 'tryThis' => array_fill(0, 3, ['name' => str_repeat('t', 40), 'source' => 'reviews']),
    ]), range(1, 8))]);

    expect(strlen(json_encode($body)))->toBeGreaterThan(16_384);
    $this->postJson('/v1/plans', $body, bearer())->assertOk();
});

describe('opening hours', function () {
    it('counts a wait once: arrive is when the doors open', function () {
        $plan = planFromSearch('2026-09-20T14:00', [['hungry', 'Trattoria Lume'], ['hungry', 'Nordic Kitchen']], ['timeFormat' => '12h']);
        [$lunch, $dinner] = $plan['stops'];

        expectTimelineToAddUp($plan);
        expect($dinner['name'])->toBe('Nordic Kitchen')                 // opens at 17:00
            ->and($dinner['arrive'])->toBe('17:00')
            ->and($dinner['waitMinutes'])->toBe(1020 - minuteOf($lunch['depart']) - $dinner['travelMinutes'])
            ->and($dinner['warning'])->toBe('Opens at 5:00 PM — you will wait about '.DayPlanPdf::duration($dinner['waitMinutes']).'.');
    });

    it('leaves later instead of waiting at the first door', function () {
        $plan = planFromSearch('2026-09-20T06:50', [['museums', 'City Museum of Art'], ['museums', 'Natural History']]);
        $first = $plan['stops'][0];

        expectTimelineToAddUp($plan);
        expect($first['name'])->toBe('Natural History')                 // the first to open, at 09:00
            ->and($first['arrive'])->toBe('09:00')
            ->and($first['waitMinutes'])->toBe(0)
            ->and($first['warning'])->toBeNull()
            ->and(minuteOf($plan['startTime']))->toBe(540 - $first['travelMinutes'])
            ->and($plan['date'])->toBe('2026-09-20');
    });

    it('sets off when asked if the first door is open, or has nothing to wait for', function (array $hours) {
        $plan = $this->postJson('/v1/plans', planBody(['localTime' => '2026-09-20T09:55', 'stops' => [
            planStop('first', 38.7090, -9.1285), planStop('second', 38.7091, -9.1284),
        ]]), bearer())->json();
        expect($plan['startTime'])->toBe('09:55');

        $body = planBody(['localTime' => '2026-09-20T09:55']);
        foreach ($body['stops'] as &$stop) {
            $stop['hours'] = $hours;
        }
        $plan = $this->postJson('/v1/plans', $body, bearer())->assertOk()->json();

        expectTimelineToAddUp($plan);
        expect($plan['startTime'])->toBe('09:55')->and($plan['waitMinutes'])->toBe(0);
    })->with([
        'unknown' => [fn () => hoursFor(null, '2026-09-20T09:55')],
        'closed all day' => [fn () => hoursFor([['open' => ['day' => 1, 'hour' => 9], 'close' => ['day' => 1, 'hour' => 17]]], '2026-09-20T09:55')],
        'always open' => [fn () => hoursFor([['open' => ['day' => 0, 'hour' => 0, 'minute' => 0]]], '2026-09-20T09:55')],
    ]);

    it('ends a visit when the place closes, and says so', function (string $timeFormat, string $closes) {
        $plan = planFromSearch('2026-09-20T16:45', [['museums', 'City Museum of Art'], ['museums', 'Museum of Design']], ['timeFormat' => $timeFormat]);
        [$cut, $next] = $plan['stops'];

        expectTimelineToAddUp($plan);
        expect($cut['name'])->toBe('City Museum of Art')                // closes at 18:00; a museum gets 90 minutes
            ->and($cut['depart'])->toBe('18:00')
            ->and($cut['dwellMinutes'])->toBe(1080 - minuteOf($cut['arrive']))->toBeLessThan(90)->toBeGreaterThanOrEqual(45)
            ->and($cut['warning'])->toBe("Closes at $closes, so this visit is cut to ".DayPlanPdf::duration($cut['dwellMinutes']).'.')
            ->and(minuteOf($next['arrive']))->toBe(1080 + $next['travelMinutes'])
            ->and($next['warning'])->toBeNull();
    })->with([['24h', '18:00'], ['12h', '6:00 PM']]);

    it('drops the model\'s order when it cuts a visit and another is about as short', function () {
        $body = planBody(['stops' => [
            planStop('north', 38.7090, -9.1400, ['hours' => ['today' => [['open' => '09:00', 'close' => '12:00']]]]),
            planStop('south', 38.6910, -9.1400),
        ]]);
        // South first saves 3 minutes on the way home, and gets to north 40 minutes before it closes.
        usePlanner(scriptedPlanner(fn (array $stops) => DayAdvice::fromUntrusted(['headline' => 'x', 'stops' => [
            ['id' => 'south', 'dwellMinutes' => 60, 'note' => ''],
            ['id' => 'north', 'dwellMinutes' => 42, 'note' => ''],
        ]], array_column($stops, 'defaultDwell', 'id'))), scriptedRouter([[0, 10, 10], [10, 0, 10], [13, 10, 0]]));

        $plan = $this->postJson('/v1/plans', $body, bearer())->assertOk()->json();

        expectTimelineToAddUp($plan);
        expect(array_column($plan['stops'], 'id'))->toBe(['north', 'south'])
            ->and(array_filter(array_column($plan['stops'], 'warning')))->toBe([])
            ->and($plan['meta']['providers']['orderedBy'])->toBe('optimizer');
    });

    it('reads closing times after midnight', function (string $localTime, array $hours, string $closes) {
        $body = planBody(['localTime' => $localTime, 'timeFormat' => '12h', 'stops' => [
            planStop('bar', 38.7000, -9.1360, ['kind' => 'Pub', 'hours' => null]), planStop('walk', 38.7001, -9.1361, ['kind' => 'Pub', 'hours' => null]),
        ]]);
        $body['stops'][0]['hours'] = $hours;
        $body['stops'][1] = ['hours' => $hours, 'dwellMinutes' => 45] + $body['stops'][1];

        $plan = $this->postJson('/v1/plans', $body, bearer())->assertOk()->json();
        $last = $plan['stops'][1];

        expectTimelineToAddUp($plan);
        expect($last['dwellMinutes'])->toBeLessThan(35)
            ->and($last['warning'])->toBe("Closes at $closes, so this visit is cut to {$last['dwellMinutes']} min.");
    })->with([
        'before midnight' => ['2026-09-20T23:50', fn () => hoursFor(daily(18, 1), '2026-09-20T23:50'), '1:00 AM'],
        'already past midnight' => ['2026-09-20T00:40', fn () => hoursFor(daily(18, 2), '2026-09-20T00:40'), '2:00 AM'],
        'closes at midnight' => ['2026-09-20T22:40', fn () => hoursFor(daily(18, 0), '2026-09-20T22:40'), '12:00 AM'],
    ]);

    it('never cuts a visit to a place that is open around the clock', function (array $periods) {
        $localTime = '2026-09-22T22:50'; // a Tuesday
        $body = planBody(['localTime' => $localTime]);
        foreach ($body['stops'] as &$stop) {
            $stop['hours'] = hoursFor($periods, $localTime);
        }

        $plan = $this->postJson('/v1/plans', $body, bearer())->assertOk()->json();

        expectTimelineToAddUp($plan);
        expect($plan['endsNextDay'])->toBeTrue()
            ->and(array_column($plan['stops'], 'dwellMinutes'))->toBe([90, 90, 90, 90])
            ->and(array_filter(array_column($plan['stops'], 'warning')))->toBe([]);
    })->with([
        'every day' => [[['open' => ['day' => 0, 'hour' => 0, 'minute' => 0]]]],
        'Monday to Friday' => [[['open' => ['day' => 1, 'hour' => 0, 'minute' => 0], 'close' => ['day' => 6, 'hour' => 0, 'minute' => 0]]]],
    ]);

    it('uses whichever opening of the day fits', function () {
        $lunchAndDinner = [['open' => '12:00', 'close' => '15:00'], ['open' => '19:00', 'close' => '23:00']];
        $body = fn (string $localTime) => planBody(['localTime' => $localTime, 'stops' => [
            planStop('bistro', 38.7003, -9.1400, ['kind' => 'Restaurant', 'hours' => ['today' => $lunchAndDinner]]),
            planStop('square', 38.7004, -9.1400, ['kind' => 'Landmark', 'hours' => ['alwaysOpen' => true]]),
        ]]);
        $bistro = fn (string $localTime) => collect($this->postJson('/v1/plans', $body($localTime), bearer())->assertOk()->json('stops'))->firstWhere('id', 'bistro');

        expect($bistro('2026-09-20T14:09'))->toMatchArray(['arrive' => '14:10', 'depart' => '15:00', 'dwellMinutes' => 50, 'waitMinutes' => 0])
            ->and($bistro('2026-09-20T14:40'))->toMatchArray(['arrive' => '19:00', 'depart' => '20:15', 'dwellMinutes' => 75]);
    });

    it('does not talk about a few minutes less', function (string $localTime, int $stay, ?string $warning) {
        $stop = $this->postJson('/v1/plans', planBody(['localTime' => $localTime, 'keepOrder' => true, 'stops' => [
            planStop('museum', 38.7003, -9.1400, ['dwellMinutes' => $stay, 'hours' => ['today' => [['open' => '10:00', 'close' => '18:00']]]]),
        ]]), bearer())->assertOk()->json('stops.0');

        expect($stop['depart'])->toBe('18:00')->and($stop['intendedMinutes'])->toBe($stay)->and($stop['warning'])->toBe($warning);
    })->with([
        'three of ninety' => ['2026-09-20T16:32', 90, null],
        'ten of ninety' => ['2026-09-20T16:39', 90, null],
        'eleven of ninety' => ['2026-09-20T16:40', 90, 'Closes at 18:00, so this visit is cut to 1 h 19 min.'],
        // Ten minutes are a lot of half an hour.
        'eight of thirty' => ['2026-09-20T17:37', 30, 'Closes at 18:00, so this visit is cut to 22 min.'],
    ]);

    it('has a short lunch rather than waiting for the evening', function (int $museum, array $lunch) {
        $plan = $this->postJson('/v1/plans', planBody(['localTime' => '2026-09-20T12:00', 'timeFormat' => '12h', 'keepOrder' => true, 'stops' => [
            planStop('museum', 38.7003, -9.1400, ['dwellMinutes' => $museum]),
            planStop('bistro', 38.7004, -9.1400, ['kind' => 'Restaurant', 'dwellMinutes' => 75, 'hours' => ['today' => [['open' => '12:00', 'close' => '14:00'], ['open' => '18:00', 'close' => '23:00']]]]),
        ]]), bearer())->assertOk()->json();

        expectTimelineToAddUp($plan);
        expect($plan['stops'][1])->toMatchArray($lunch);
    })->with([
        'most of it fits' => [75, ['arrive' => '13:17', 'depart' => '14:00', 'warning' => 'Closes at 2:00 PM, so this visit is cut to 43 min.']],
        'little of it fits' => [90, ['arrive' => '13:32', 'depart' => '14:00', 'warning' => 'Closes at 2:00 PM, only 28 min after you get there.']],
        'too late for lunch' => [120, ['arrive' => '18:00', 'depart' => '19:15', 'warning' => 'Opens at 6:00 PM — you will wait about 3 h 58 min.']],
    ]);

    it('puts something between lunch and dinner', function (string $localTime) {
        $at = fn (string $id, float $lat, float $lng, string $kind) => planStop($id, $lat, $lng, ['kind' => $kind, 'hours' => ['today' => [$kind === 'Museum' ? ['open' => '10:00', 'close' => '18:00'] : ['open' => '11:30', 'close' => '23:00']]]]);
        $plan = $this->postJson('/v1/plans', planBody(['localTime' => $localTime, 'stops' => [
            $at('modern', 38.7030, -9.1400, 'Museum'), $at('lunch', 38.7010, -9.1370, 'Restaurant'),
            $at('design', 38.6980, -9.1390, 'Museum'), $at('dinner', 38.6990, -9.1420, 'Restaurant'),
        ]]), bearer())->assertOk()->json();

        $meals = array_keys(array_filter(array_column($plan['stops'], 'kind'), fn (string $kind) => $kind === 'Restaurant'));
        expectTimelineToAddUp($plan);
        expect($meals[1] - $meals[0])->toBeGreaterThan(1);
    })->with(['2026-09-20T10:00', '2026-09-20T11:00']);

    it('is shut on the holiday, though it is "always" open', function () {
        // As a day that was kept before December 2026 still says it.
        $body = planBody(['localTime' => '2026-12-25T12:00']);
        $body['stops'][0]['hours'] = ['status' => 'closed', 'alwaysOpen' => true, 'today' => []];
        $stops = collect($this->postJson('/v1/plans', $body, bearer())->assertOk()->json('stops'))->keyBy('id');

        expect($stops['north-east']['warning'])->toBe('Likely closed when you get there.')->and($stops['south-east']['warning'])->toBeNull();
    });

    it('says both when a place opens late and closes early', function () {
        $plan = $this->postJson('/v1/plans', planBody(['timeFormat' => '12h', 'stops' => [
            planStop('square', 38.7003, -9.1400, ['kind' => 'Landmark', 'hours' => ['alwaysOpen' => true]]),
            planStop('chapel', 38.7004, -9.1400, ['hours' => ['today' => [['open' => '12:00', 'close' => '13:00']]]]),
        ]]), bearer())->assertOk()->json();

        expectTimelineToAddUp($plan);
        $chapel = $plan['stops'][1];
        expect($chapel['id'])->toBe('chapel')
            ->and($chapel['warning'])->toBe('Opens at 12:00 PM — you will wait about '.DayPlanPdf::duration($chapel['waitMinutes']).'. Closes at 1:00 PM, so this visit is cut to 1 h.');
    });

    it('prints the cut visit and the time to leave in the PDF', function () {
        $plan = planFromSearch('2026-09-20T07:10', [['museums', 'City Museum of Art'], ['hungry', 'Market Hall'], ['hungry', 'Nordic Kitchen']], ['timeFormat' => '12h']);
        $late = planFromSearch('2026-09-20T16:45', [['museums', 'City Museum of Art'], ['museums', 'Museum of Design']], ['timeFormat' => '12h']);
        $html = fn (array $plan) => DayPlanPdf::html(['units' => 'metric', 'timeFormat' => '12h', 'plan' => $plan]);

        expect($plan['startTime'])->not->toBe('07:10')
            ->and($html($plan))->toContain('Leave at '.DayPlanPdf::clock($plan['startTime'], '12h'))
            ->and($html($late))->toContain(DayPlanPdf::clock($late['stops'][0]['arrive'], '12h').' – 6:00 PM')
            ->toContain(DayPlanPdf::duration($late['stops'][0]['dwellMinutes']).' here')
            ->toContain($late['stops'][0]['warning']);

        foreach ([$plan, $late] as $shown) {
            $this->postJson('/v1/plans/pdf', ['units' => 'metric', 'timeFormat' => '12h', 'plan' => $shown], bearer())->assertOk();
        }
    });
});

it('treats unknown and round-the-clock hours as always visitable', function () {
    $body = planBody(['localTime' => '2026-09-20T23:00', 'stops' => [
        planStop('park', 38.7090, -9.1285, ['hours' => ['status' => 'open', 'alwaysOpen' => true, 'today' => [['open' => '00:00', 'close' => '24:00']]]]),
        planStop('mystery', 38.6910, -9.1515, ['hours' => ['status' => 'unknown', 'today' => []]]),
    ]]);

    $response = $this->postJson('/v1/plans', $body, bearer())->assertOk();

    expect(array_filter(array_column($response->json('stops'), 'warning')))->toBe([])
        ->and($response->json('endsNextDay'))->toBeTrue();
});

it('validates the request', function (Closure $mutate, string $field) {
    $body = planBody();
    $mutate($body);

    $this->postJson('/v1/plans', $body, bearer())->assertStatus(422)->assertJsonStructure(['error' => ['details' => [$field]]]);
})->with([
    'one stop only' => [function (&$b) {
        $b['stops'] = [$b['stops'][0]];
    }, 'stops'],
    'nine stops' => [function (&$b) {
        $b['stops'] = array_map(fn ($i) => planStop("s$i", 38.7, -9.14), range(1, 9));
    }, 'stops'],
    'duplicate ids' => [function (&$b) {
        $b['stops'][1]['id'] = $b['stops'][0]['id'];
    }, 'stops.0.id'],
    'bad mode' => [function (&$b) {
        $b['mode'] = 'fly';
    }, 'mode'],
    'bad time' => [function (&$b) {
        $b['localTime'] = 'noon';
    }, 'localTime'],
    'bad coordinate' => [function (&$b) {
        $b['stops'][0]['lat'] = 123;
    }, 'stops.0.lat'],
    'bad window' => [function (&$b) {
        $b['stops'][0]['hours']['today'] = [['open' => '9am', 'close' => '17:00']];
    }, 'stops.0.hours.today.0.open'],
    'name too long' => [function (&$b) {
        $b['stops'][0]['name'] = str_repeat('x', 161);
    }, 'stops.0.name'],
    'missing origin' => [function (&$b) {
        unset($b['origin']);
    }, 'origin.lat'],
]);

it('shares the expensive-call rate limit', function () {
    config(['odyssey.rate_limits.search' => 1]);
    $headers = bearer();

    $this->postJson('/v1/plans', planBody(), $headers)->assertOk();
    $this->postJson('/v1/plans', planBody(), $headers)->assertStatus(429);
});

describe('a chosen stay', function () {
    it('wins over the advice, whoever orders the day', function () {
        usePlanner(scriptedPlanner(function (array $stops) {
            // The model is told, so that it can plan around it; the stop nobody touched says nothing.
            expect(array_column($stops, 'chosenStay', 'id'))->toBe(['north-east' => 150]);

            return DayAdvice::fromUntrusted(['headline' => 'x', 'stops' => array_map(
                fn (array $stop) => ['id' => $stop['id'], 'dwellMinutes' => 40, 'note' => ''], $stops,
            )], array_column($stops, 'defaultDwell', 'id'));
        }));
        $body = planBody();
        $body['stops'][0]['dwellMinutes'] = 150;
        $body['stops'][1]['dwellMinutes'] = null;

        $plan = $this->postJson('/v1/plans', $body, bearer())->assertOk()->json();
        $stays = array_column($plan['stops'], 'dwellMinutes', 'id');

        expectTimelineToAddUp($plan);
        expect($stays['north-east'])->toBe(150)->and($stays['south-west'])->toBe(40)
            ->and(array_column($plan['stops'], 'intendedMinutes', 'id'))->toBe($stays);
    });

    it('is cut at closing time like any other, and is still known afterwards', function (bool $keepOrder) {
        $body = planBody(['keepOrder' => $keepOrder, 'stops' => [
            planStop('museum', 38.7003, -9.1400, ['dwellMinutes' => 240, 'hours' => ['today' => [['open' => '09:00', 'close' => '12:40']]]]),
            planStop('square', 38.7004, -9.1400, ['dwellMinutes' => 15, 'hours' => ['alwaysOpen' => true]]),
        ]]);

        $museum = $this->postJson('/v1/plans', $body, bearer())->assertOk()->json('stops.0');

        expect($museum)->toMatchArray(['id' => 'museum', 'depart' => '12:40', 'intendedMinutes' => 240, 'dwellMinutes' => 760 - minuteOf($museum['arrive'])])
            ->and($museum['warning'])->toBe('Closes at 12:40, so this visit is cut to '.DayPlanPdf::duration($museum['dwellMinutes']).'.');
    })->with(['ordered for them' => false, 'their order' => true]);

    it('is between a quarter of an hour and eight hours', function (mixed $minutes, int $status) {
        $body = planBody();
        $body['stops'][0]['dwellMinutes'] = $minutes;

        $this->postJson('/v1/plans', $body, bearer())->assertStatus($status);
    })->with([[14, 422], [15, 200], [480, 200], [481, 422], [22.5, 422], ['long', 422]]);

    it('can be any stay the advice gives', function () {
        // A model may say "ten minutes"; what comes back must be good to send again.
        usePlanner(scriptedPlanner(fn (array $stops) => DayAdvice::fromUntrusted(['headline' => 'x', 'stops' => array_map(
            fn (array $stop) => ['id' => $stop['id'], 'dwellMinutes' => 1, 'note' => ''], $stops,
        )], array_column($stops, 'defaultDwell', 'id'))));
        $body = planBody();
        $plan = $this->postJson('/v1/plans', $body, bearer())->assertOk()->json();

        $this->postJson('/v1/plans', ['keepOrder' => true, 'stops' => stopsOf($plan, $body['stops'])] + $body, bearer())->assertOk();
    });
});

describe('a day that closes too soon', function () {
    $body = fn (string $localTime, array $hours, array $overrides = []) => planBody(['localTime' => $localTime, 'keepOrder' => true, 'stops' => [
        planStop('museum', 38.7003, -9.1400, ['dwellMinutes' => 90, 'hours' => ['today' => $hours]]),
    ], ...$overrides]);

    it('says how little is left, and keeps to it', function (string $timeFormat, string $closes) use ($body) {
        $plan = $this->postJson('/v1/plans', $body('2026-09-20T17:29', [['open' => '10:00', 'close' => '18:00']], ['timeFormat' => $timeFormat]), bearer())->assertOk()->json();

        expectTimelineToAddUp($plan);
        expect($plan['stops'][0])->toMatchArray(['arrive' => '17:30', 'depart' => '18:00', 'dwellMinutes' => 30, 'intendedMinutes' => 90,
            'warning' => "Closes at $closes, only 30 min after you get there."]);
    })->with([['24h', '18:00'], ['12h', '6:00 PM']]);

    it('says closed only when it is', function (string $localTime, ?string $warning) use ($body) {
        $stop = $this->postJson('/v1/plans', $body($localTime, [['open' => '10:00', 'close' => '18:00']]), bearer())->assertOk()->json('stops.0');

        expect($stop['warning'])->toBe($warning);
    })->with([
        'all of it' => ['2026-09-20T16:29', null],
        'half of it' => ['2026-09-20T17:14', 'Closes at 18:00, so this visit is cut to 45 min.'],
        'less than half' => ['2026-09-20T17:15', 'Closes at 18:00, only 44 min after you get there.'],
        'one minute' => ['2026-09-20T17:58', 'Closes at 18:00, only 1 min after you get there.'],
        'none' => ['2026-09-20T17:59', 'Likely closed when you get there.'],
    ]);

    it('says it for a place that opens later, too', function () {
        $plan = $this->postJson('/v1/plans', planBody(['keepOrder' => true, 'timeFormat' => '12h', 'stops' => [
            planStop('square', 38.7003, -9.1400, ['dwellMinutes' => 60, 'hours' => ['alwaysOpen' => true]]),
            planStop('chapel', 38.7004, -9.1400, ['dwellMinutes' => 90, 'hours' => ['today' => [['open' => '12:00', 'close' => '12:30']]]]),
        ]]), bearer())->assertOk()->json();

        expectTimelineToAddUp($plan);
        expect($plan['stops'][1])->toMatchArray(['arrive' => '12:00', 'depart' => '12:30',
            'warning' => "Opens at 12:00 PM — you will wait about {$plan['stops'][1]['waitMinutes']} min. Closes at 12:30 PM, only 30 min after it opens."]);
    });

    it('goes there first when somebody else orders the day', function () {
        $plan = $this->postJson('/v1/plans', planBody(['localTime' => '2026-09-20T16:30', 'stops' => [
            planStop('square', 38.7003, -9.1400, ['hours' => ['alwaysOpen' => true]]),
            planStop('museum', 38.7090, -9.1400, ['hours' => ['today' => [['open' => '10:00', 'close' => '18:00']]]]),
        ]]), bearer())->assertOk()->json();

        expect(array_column($plan['stops'], 'id'))->toBe(['museum', 'square'])
            ->and($plan['stops'][0]['warning'])->toStartWith('Closes at 18:00, so this visit is cut to');
    });
});

it('puts a restaurant at a meal time when the way there is no longer', function (string $localTime, string $kind, array $expected) {
    // Both a few steps away in opposite directions: only the meal can decide.
    $body = planBody(['localTime' => $localTime, 'stops' => [
        planStop('table', 38.7010, -9.1400, ['kind' => $kind, 'hours' => ['alwaysOpen' => true]]),
        planStop('museum', 38.6990, -9.1400, ['hours' => ['alwaysOpen' => true]]),
    ]]);

    expect(array_column($this->postJson('/v1/plans', $body, bearer())->assertOk()->json('stops'), 'id'))->toBe($expected);
})->with([
    'lunch after the museum' => ['2026-09-20T10:15', 'Restaurant', ['museum', 'table']],
    'lunch before the museum' => ['2026-09-20T13:30', 'Restaurant', ['table', 'museum']],
    'dinner after the museum' => ['2026-09-20T16:15', 'Steak house', ['museum', 'table']],
]);

describe('a day changed by hand', function () {
    beforeEach(function () {
        $this->router = countingRouter();
        usePlanner(new HeuristicLlm, $this->router);
        $this->body = planBody();
        $this->plan = $this->postJson('/v1/plans', $this->body, bearer())->assertOk()->json();
        $this->stops = stopsOf($this->plan, $this->body['stops']);

        // From here on nobody may ask a model.
        usePlanner(silentPlanner(), $this->router);
        $this->router->matrices = 0;
        $this->router->loops = [];
        $this->change = fn (array $stops, array $overrides = []) => $this->postJson('/v1/plans', [...$this->body, 'keepOrder' => true, 'stops' => $stops, ...$overrides], bearer());
    });

    it('gives the same day back when nothing changed, and asks nobody', function () {
        $again = ($this->change)($this->stops)->assertOk()->json();

        expect(array_diff_key($again, ['headline' => 1, 'meta' => 1, 'stops' => 1]))->toBe(array_diff_key($this->plan, ['headline' => 1, 'meta' => 1, 'stops' => 1]))
            ->and(array_map(fn (array $stop) => ['note' => ''] + $stop, $again['stops']))->toEqual(array_map(fn (array $stop) => ['note' => ''] + $stop, $this->plan['stops']))
            ->and($again['headline'])->toBeNull()
            ->and($again['meta']['providers'])->toBe(['llm' => null, 'routing' => 'google', 'orderedBy' => 'person'])
            ->and($this->router->matrices)->toBe(0)
            ->and($this->router->loops)->toBe([]);
    });

    it('keeps the order it is given, however bad', function () {
        // Across the square and back.
        $zigzag = [$this->stops[0], $this->stops[2], $this->stops[1], $this->stops[3]];
        $plan = ($this->change)($zigzag)->assertOk()->json();

        expectTimelineToAddUp($plan);
        expect(array_column($plan['stops'], 'id'))->toBe(array_column($zigzag, 'id'))
            ->and(array_column($plan['stops'], 'order'))->toBe([1, 2, 3, 4])
            ->and($plan['travelMinutes'])->toBeGreaterThan($this->plan['travelMinutes'])
            // one route, for the line on the map; the travel times come with it
            ->and($this->router->matrices)->toBe(0)
            ->and($this->router->loops)->toBe([5]);
    });

    it('moves everything after a longer stay, and asks nobody', function () {
        $this->stops[1]['dwellMinutes'] += 30;
        $plan = ($this->change)($this->stops)->assertOk()->json();

        expectTimelineToAddUp($plan);
        expect($plan['stops'][0]['depart'])->toBe($this->plan['stops'][0]['depart'])
            ->and($plan['stops'][1]['dwellMinutes'])->toBe($this->plan['stops'][1]['dwellMinutes'] + 30)
            ->and(minuteOf($plan['stops'][2]['arrive']))->toBe(minuteOf($this->plan['stops'][2]['arrive']) + 30)
            ->and($plan['encodedPolyline'])->toBe($this->plan['encodedPolyline'])
            ->and($this->router->matrices)->toBe(0)
            ->and($this->router->loops)->toBe([]);
    });

    it('goes on when a stop is taken out, down to a single one', function () {
        foreach ([3, 2, 1] as $left) {
            $plan = ($this->change)(array_slice($this->stops, 0, $left))->assertOk()->json();

            expectTimelineToAddUp($plan);
            expect($plan['stops'])->toHaveCount($left);
        }

        expect($this->router->loops)->toBe([4, 3, 2])->and($this->router->matrices)->toBe(0);
        ($this->change)([])->assertStatus(422);
    });

    it('has a stay for a stop that comes without one', function () {
        unset($this->stops[0]['dwellMinutes']);

        expect(($this->change)($this->stops)->assertOk()->json('stops.0.dwellMinutes'))->toBe(90); // museum default
    });

    it('still leaves later, waits, cuts and warns', function () {
        $plan = ($this->change)([
            planStop('late', 38.7090, -9.1285, ['dwellMinutes' => 60, 'hours' => ['today' => [['open' => '12:00', 'close' => '20:00']]]]),
            planStop('short', 38.7090, -9.1284, ['dwellMinutes' => 60, 'hours' => ['today' => [['open' => '10:00', 'close' => '13:40']]]]),
            planStop('evening', 38.7090, -9.1283, ['dwellMinutes' => 60, 'hours' => ['today' => [['open' => '19:00', 'close' => '23:00']]]]),
            planStop('over', 38.7090, -9.1282, ['dwellMinutes' => 60, 'hours' => ['today' => [['open' => '10:00', 'close' => '18:00']]]]),
        ], ['timeFormat' => '12h'])->assertOk()->json();

        expectTimelineToAddUp($plan);
        expect($plan['startTime'])->toBe(sprintf('11:%02d', 60 - $plan['stops'][0]['travelMinutes']))
            ->and($plan['stops'][0])->toMatchArray(['arrive' => '12:00', 'warning' => null])
            ->and($plan['stops'][1]['warning'])->toBe("Closes at 1:40 PM, so this visit is cut to {$plan['stops'][1]['dwellMinutes']} min.")
            ->and($plan['stops'][2]['warning'])->toStartWith('Opens at 7:00 PM — you will wait about')
            ->and($plan['stops'][3]['warning'])->toBe('Likely closed when you get there.');
    });

    it('uses the travel times it knows when no route comes, and estimates the rest', function () {
        $this->router->down = true;

        $known = ($this->change)([$this->stops[1], $this->stops[0]])->assertOk()->json();
        $straight = (new EstimatedTravel)->loop([
            new Coordinates(38.7, -9.14), new Coordinates($this->stops[1]['lat'], $this->stops[1]['lng']), new Coordinates($this->stops[0]['lat'], $this->stops[0]['lng']),
        ], 'walk')['legs'];

        expectTimelineToAddUp($known);
        expect($known['encodedPolyline'])->toBeNull()
            ->and($known['meta']['providers']['routing'])->toBe('google')
            ->and($known['stops'][0]['travelMinutes'])->toBe($straight[0]['minutes'] + 1) // on the road, from before
            ->and($this->router->matrices)->toBe(0);

        $new = ($this->change)([planStop('new', 38.7200, -9.1400), $this->stops[0]])->assertOk()->json();
        expect($new['meta']['providers']['routing'])->toBe('estimate')
            ->and($new['stops'][0]['travelMinutes'])->toBe((new EstimatedTravel)->loop([new Coordinates(38.7, -9.14), new Coordinates(38.72, -9.14)], 'walk')['legs'][0]['minutes'])
            ->and($this->router->matrices)->toBe(0);

        // A route that failed is not remembered as "there is none".
        $this->router->down = false;
        expect(($this->change)([$this->stops[1], $this->stops[0]])->json('encodedPolyline'))->not->toBeNull();
    });

    it('has a limit of its own, which nothing else can borrow', function () {
        config(['odyssey.rate_limits.search' => 1, 'odyssey.rate_limits.plan_edit' => 2]);
        $this->app['cache']->store()->flush();
        $headers = bearer();
        $edit = ['keepOrder' => true, 'stops' => $this->stops] + $this->body;

        // Two changes do not use up the one search, and the search does not use up a change.
        $this->postJson('/v1/plans', $edit, $headers)->assertOk();
        $this->postJson('/v1/venues/search', searchBody(['keepOrder' => true]), $headers)->assertOk();
        $this->postJson('/v1/venues/search', searchBody(['keepOrder' => true]), $headers)->assertStatus(429);
        $this->postJson('/v1/plans', $this->body, $headers)->assertStatus(429);
        $this->postJson('/v1/plans', ['keepOrder' => false] + $edit, $headers)->assertStatus(429);
        $this->postJson('/v1/plans', $edit, $headers)->assertOk();
        $this->postJson('/v1/plans', $edit, $headers)->assertStatus(429);
    });

    it('takes only a yes or a no', function () {
        ($this->change)($this->stops, ['keepOrder' => 'please'])->assertStatus(422)->assertJsonStructure(['error' => ['details' => ['keepOrder']]]);
    });

    it('prints, without a headline and with one stop', function () {
        $plan = ($this->change)([$this->stops[0]])->assertOk()->json();
        $html = DayPlanPdf::html(['units' => 'metric', 'plan' => $plan]);

        expect($html)->not->toContain('class="lede"')->toContain('Back at the start at '.$plan['returnLeg']['arrive'])
            ->and(substr($this->postJson('/v1/plans/pdf', ['units' => 'metric', 'plan' => $plan], bearer())->assertOk()->getContent(), 0, 5))->toBe('%PDF-');
        unset($plan['headline']);
        $this->postJson('/v1/plans/pdf', ['units' => 'metric', 'plan' => $plan], bearer())->assertOk();
    });
});

describe('the roads of a day, kept for a quarter of an hour', function () {
    it('asks for a day once', function () {
        usePlanner(new HeuristicLlm, $router = countingRouter());

        $first = $this->postJson('/v1/plans', planBody(), bearer())->assertOk()->json();
        $second = $this->postJson('/v1/plans', planBody(), bearer())->assertOk()->json();

        expect($second)->toBe($first)->and($router->matrices)->toBe(1)->and($router->loops)->toBe([5]);
    });

    it('asks again for another start, another way of going, and once they are old', function (array $change, int $minutesLater) {
        usePlanner(new HeuristicLlm, $router = countingRouter());
        $this->postJson('/v1/plans', planBody(), bearer())->assertOk();

        $this->travel($minutesLater)->minutes();
        $this->postJson('/v1/plans', planBody($change), bearer())->assertOk();

        expect($router->matrices)->toBe(2)->and($router->loops)->toHaveCount(2);
    })->with([
        // Twenty metres: a search would call that the same place, but this answer draws a line to the door.
        'next door' => [['origin' => ['lat' => 38.7002, 'lng' => -9.1400]], 0],
        'by car' => [['mode' => 'drive'], 0],
        'sixteen minutes later' => [[], 16],
    ]);

    it('forgets a failure at once', function () {
        usePlanner(new HeuristicLlm, $router = countingRouter());
        $router->down = true;
        expect($this->postJson('/v1/plans', planBody(), bearer())->assertOk()->json('meta.providers.routing'))->toBe('estimate');

        $router->down = false;
        expect($this->postJson('/v1/plans', planBody(), bearer())->assertOk()->json('meta.providers.routing'))->toBe('google');
    });

    it('never puts a coordinate, a name or an address in a key', function () {
        usePlanner(new HeuristicLlm, countingRouter());
        $this->postJson('/v1/plans', planBody(), bearer())->assertOk();

        $keys = array_filter(array_keys((fn () => $this->storage)->call(app('cache')->store()->getStore())), fn (string $key) => str_contains($key, 'travel:'));

        // 20 legs between five points, and one loop.
        expect($keys)->toHaveCount(21);
        foreach ($keys as $key) {
            expect($key)->toMatch('/^ody:v1:travel:[0-9a-f]{64}$/');
        }
    });

    it('plans on when the cache is down', function () {
        app()->instance(CacheFactory::class, new class implements CacheFactory
        {
            public function store($name = null)
            {
                return new Repository(new class extends ArrayStore
                {
                    public function get($key)
                    {
                        throw new RuntimeException('down');
                    }

                    public function many(array $keys)
                    {
                        throw new RuntimeException('down');
                    }

                    public function put($key, $value, $seconds)
                    {
                        throw new RuntimeException('down');
                    }

                    public function putMany(array $values, $seconds)
                    {
                        throw new RuntimeException('down');
                    }
                });
            }
        });
        app()->forgetInstance(ResponseCache::class);
        usePlanner(new HeuristicLlm, countingRouter());

        expect($this->postJson('/v1/plans', planBody(), bearer())->assertOk()->json('meta.providers.routing'))->toBe('google');
    });
});

describe('PDF export', function () {
    $pdfBody = function (array $overrides = []): array {
        $plan = test()->postJson('/v1/plans', planBody(), bearer())->json();

        return array_replace_recursive(['units' => 'metric', 'locationLabel' => 'Lisbon', 'plan' => $plan], $overrides);
    };

    it('returns a styled PDF download', function () use ($pdfBody) {
        $response = $this->postJson('/v1/plans/pdf', $pdfBody(), bearer())->assertOk();

        expect($response->headers->get('Content-Type'))->toBe('application/pdf')
            ->and($response->headers->get('Content-Disposition'))->toBe('attachment; filename="odyssey-day-plan-2026-09-20.pdf"')
            ->and(substr($response->getContent(), 0, 5))->toBe('%PDF-')
            ->and(strlen($response->getContent()))->toBeGreaterThan(3000);
    });

    it('renders every stop, escaped, in the chosen units', function () use ($pdfBody) {
        $body = $pdfBody(['units' => 'imperial']);
        $body['plan']['stops'][0]['name'] = '<script>alert(1)</script> & Sons';

        $html = DayPlanPdf::html($body);

        expect($html)->toContain('&lt;script&gt;alert(1)&lt;/script&gt; &amp; Sons')
            ->not->toContain('<script>alert')
            ->toContain('Your day around Lisbon')
            ->toContain(' mi')
            ->toContain('Back in Lisbon at '.$body['plan']['returnLeg']['arrive']);

        foreach ($body['plan']['stops'] as $stop) {
            expect($html)->toContain($stop['arrive'].' – '.$stop['depart']);
        }
    });

    it('speaks as the Day screen does', function (?string $label, string $title, string $leave, string $back) use ($pdfBody) {
        $html = DayPlanPdf::html($pdfBody(['locationLabel' => $label, 'timeFormat' => '12h', 'plan' => [
            'date' => '2026-12-23', 'startTime' => '12:41', 'returnLeg' => ['arrive' => '17:45'],
        ]]));

        expect($html)->toContain('Wed, Dec 23')->toContain("<h1>$title</h1>")->toContain(">$leave<")->toContain(">$back<")
            ->toContain('the published opening hours')->not->toContain('today')->not->toContain('home');
    })->with([
        'a named place' => ['SoHo, New York', 'Your day around SoHo, New York', 'Leave SoHo at 12:41 PM', 'Back in SoHo at 5:45 PM'],
        'a place without a name' => ['My day', 'Your day', 'Leave at 12:41 PM', 'Back at the start at 5:45 PM'],
        'none' => [null, 'Your day', 'Leave at 12:41 PM', 'Back at the start at 5:45 PM'],
    ]);

    it('has no signs its font does not have', function (?string $text, ?string $printed) {
        expect(DayPlanPdf::printable($text))->toBe($printed);
    })->with([
        'as it is' => ['Café Šansa & Søn (upstairs), №5', 'Café Šansa & Søn (upstairs), №5'],
        'Greek and Russian' => ['Ακρόπολη, Эрмитаж', 'Ακρόπολη, Эрмитаж'],
        'both ways' => ['東京国立博物館 (Tokyo National Museum)', 'Tokyo National Museum'],
        'an address' => ['13-9 Uenokōen, 台東区, Tokyo 110-8712, Japan', '13-9 Uenokōen, Tokyo 110-8712, Japan'],
        'Japanese only' => ['日本、〒110-8712 東京都台東区上野公園13−9', null],
        // "ー" belongs to no script, and is in half of all Japanese names.
        'Japanese with a long vowel' => ['東京スカイツリー', null],
        'and beside its own translation' => ['東京タワー - Tokyo Tower', 'Tokyo Tower'],
        'a company, in one sign' => ['㈱ Meiji', 'Meiji'],
        'a gap before a full stop' => ['Go up at dusk; then ソラマチ.', 'Go up at dusk; then.'],
        'Korean and an emoji' => ['경복궁 Palace 🏯', 'Palace'],
        'a number for a name' => ['1884', '1884'],
        // The letters are there, but they would be printed from left to right.
        'Arabic and Hebrew' => ['متحف قطر الوطني · מוזיאון', null],
        'nothing' => [null, null],
    ]);

    it('prints no empty boxes in the headline, the notes and what to try', function () use ($pdfBody) {
        $body = $pdfBody(['plan' => ['headline' => 'Up the 東京スカイツリー first.', 'stops' => [
            ['name' => '東京スカイツリー', 'kind' => 'Observation deck', 'note' => '展望台は混雑します。', 'tryThis' => [['name' => 'もんじゃ焼き', 'source' => 'reviews']]],
            ['note' => 'Ask for the ラーメン.'],
        ]]]);
        $body['plan']['stops'][1]['tryThis'] = [['name' => 'コーヒー', 'source' => 'reviews'], ['name' => 'Melon pan', 'source' => 'well_known']];
        $html = DayPlanPdf::html($body);

        expect($html)->not->toMatch('/[\x{2FF0}-\x{9FFF}]/u')
            ->toContain('Up the first.')->toContain('<div class="name">Observation deck</div>')->toContain('Ask for the.')
            // Said of what is left: the one from the reviews could not be printed.
            ->toContain('Melon pan <span class="src">(widely known)')
            ->and(substr_count($html, '>Try<'))->toBe(1);
    });

    it('keeps a very long word on the page, and the times beside it', function (string $word) use ($pdfBody) {
        $body = $pdfBody(['timeFormat' => '12h', 'locationLabel' => $word, 'plan' => ['headline' => $word, 'stops' => [
            ['name' => $word, 'address' => $word, 'knownFor' => $word, 'note' => $word, 'arrive' => '10:00', 'depart' => '12:15'],
        ]]]);
        $pdf = new Dompdf(['defaultFont' => 'DejaVu Sans']);
        $pdf->loadHtml(DayPlanPdf::html($body), 'UTF-8');
        $pdf->setPaper('A4');

        // Where each text ends, from the left edge of the paper.
        $ends = [];
        $pdf->setCallbacks([['event' => 'end_frame', 'f' => function (Frame $frame) use (&$ends) {
            $text = trim($frame->get_node()->nodeType === XML_TEXT_NODE ? $frame->get_node()->nodeValue : '');
            if ($text !== '') {
                $ends[$text] = max($ends[$text] ?? 0, $frame->get_position('x') + $frame->get_margin_width());
            }
        }]]);
        $pdf->render();

        // The paper is 595 points wide, with a margin of 42.
        expect(max($ends))->toBeLessThan(554)->and($ends['10:00 AM – 12:15 PM'])->toBeGreaterThan(530);
    })->with(['Donaudampfschifffahrtsgesellschaftskapitänsmützenmuseum', str_repeat('W', 120)]);

    it('keeps the way to a stop with it, and the foot of the page free', function () use ($pdfBody) {
        $body = $pdfBody(['timeFormat' => '12h']);
        $body['plan']['stops'] = array_map(fn (int $i) => ['order' => $i, 'travelMinutes' => 100 + $i, 'warning' => 'A warning.', 'address' => 'Rua 1'] + $body['plan']['stops'][0], range(1, 8));
        $pdf = new Dompdf(['defaultFont' => 'DejaVu Sans']);
        $pdf->loadHtml(DayPlanPdf::html($body), 'UTF-8');
        $pdf->setPaper('A4');

        // Where each text ends up: [page, distance from the top].
        $at = [];
        $foot = [];
        $pdf->setCallbacks([['event' => 'end_frame', 'f' => function (Frame $frame, Canvas $canvas) use (&$at, &$foot) {
            $text = trim($frame->get_node()->nodeType === XML_TEXT_NODE ? $frame->get_node()->nodeValue : '');
            if ($text !== '') {
                $y = $frame->get_position('y');
                preg_match('/published opening hours|All rights reserved/', $text) === 1 ? $foot[] = $y : $at[$text][] = [$canvas->get_page_number(), $y];
            }
        }]]);
        $pdf->render();

        expect($pdf->getCanvas()->get_page_count())->toBeGreaterThan(1)->and($foot)->not->toBeEmpty();
        foreach (range(1, 8) as $i) {
            expect($at['Walk '.DayPlanPdf::duration(100 + $i).' · '.DayPlanPdf::distance($body['plan']['stops'][0]['distanceMeters'], 'metric')][0][0])->toBe($at[(string) $i][0][0]);
        }
        expect(max(array_column(array_merge(...array_values($at)), 1)))->toBeLessThan(min($foot) - 10);
    });

    it('formats distances and durations', function () {
        expect(DayPlanPdf::distance(450, 'metric'))->toBe('450 m')
            ->and(DayPlanPdf::distance(2890, 'metric'))->toBe('2.9 km')
            ->and(DayPlanPdf::distance(100, 'imperial'))->toBe('330 ft')
            ->and(DayPlanPdf::distance(2890, 'imperial'))->toBe('1.8 mi')
            ->and(DayPlanPdf::duration(45))->toBe('45 min')
            ->and(DayPlanPdf::duration(120))->toBe('2 h')
            ->and(DayPlanPdf::duration(135))->toBe('2 h 15 min');
    });

    it('rejects malformed plans', function (Closure $mutate, string $field) use ($pdfBody) {
        $body = $pdfBody();
        $mutate($body);

        $this->postJson('/v1/plans/pdf', $body, bearer())->assertStatus(422)->assertJsonStructure(['error' => ['details' => [$field]]]);
    })->with([
        'no units' => [function (&$b) {
            unset($b['units']);
        }, 'units'],
        'bad date' => [function (&$b) {
            $b['plan']['date'] = '../../etc/passwd';
        }, 'plan.date'],
        'huge note' => [function (&$b) {
            $b['plan']['stops'][0]['note'] = str_repeat('x', 5000);
        }, 'plan.stops.0.note'],
        'no stops' => [function (&$b) {
            $b['plan']['stops'] = [];
        }, 'plan.stops'],
        'bad clock' => [function (&$b) {
            $b['plan']['stops'][0]['arrive'] = '25:99';
        }, 'plan.stops.0.arrive'],
    ]);
});

it('binds the live LLM as day planner when it can plan days', function () {
    expect(app(LlmProvider::class))->toBeInstanceOf(DayPlanner::class);
});

describe('12-hour time format', function () {
    it('converts clock strings', function () {
        expect(DayPlanPdf::clock('00:05', '12h'))->toBe('12:05 AM')
            ->and(DayPlanPdf::clock('09:30', '12h'))->toBe('9:30 AM')
            ->and(DayPlanPdf::clock('12:00', '12h'))->toBe('12:00 PM')
            ->and(DayPlanPdf::clock('23:59', '12h'))->toBe('11:59 PM')
            ->and(DayPlanPdf::clock('14:05', '24h'))->toBe('14:05');
    });

    it('writes warnings in the requested format but keeps machine times as HH:mm', function () {
        $body = planBody(['timeFormat' => '12h', 'stops' => [
            planStop('dinner', 38.7090, -9.1285, ['hours' => ['today' => [['open' => '19:00', 'close' => '23:00']]]]),
            planStop('gallery', 38.7090, -9.1515),
        ]]);

        $dinner = collect($this->postJson('/v1/plans', $body, bearer())->assertOk()->json('stops'))->firstWhere('id', 'dinner');

        expect($dinner['warning'])->toContain('Opens at 7:00 PM')->and($dinner['arrive'])->toBe('19:00');
    });

    it('writes the notes and the headline in the requested format too', function () {
        usePlanner(scriptedPlanner(fn (array $stops) => DayAdvice::fromUntrusted(['headline' => 'Museums until 16:00, then the river.', 'stops' => [
            ['id' => 'north-east', 'dwellMinutes' => 30, 'note' => 'Open until 22:00, so there is no rush.'],
        ]], array_column($stops, 'defaultDwell', 'id'))));

        $plan = fn (string $format) => $this->postJson('/v1/plans', planBody(['timeFormat' => $format]), bearer())->assertOk()->json();
        $note = fn (array $plan) => collect($plan['stops'])->firstWhere('id', 'north-east')['note'];

        expect($note($plan('12h')))->toBe('Open until 10:00 PM, so there is no rush.')
            ->and($plan('12h')['headline'])->toBe('Museums until 4:00 PM, then the river.')
            ->and($note($plan('24h')))->toBe('Open until 22:00, so there is no rush.');
    });

    it('renders the PDF in 12-hour time and rejects unknown formats', function () {
        $plan = $this->postJson('/v1/plans', planBody(), bearer())->json();
        $html = DayPlanPdf::html(['units' => 'metric', 'timeFormat' => '12h', 'plan' => $plan]);

        expect($html)->toContain('Leave at 10:00 AM')->not->toContain($plan['stops'][0]['arrive'].' –');

        $this->postJson('/v1/plans/pdf', ['units' => 'metric', 'timeFormat' => '12h', 'plan' => $plan], bearer())->assertOk();
        $this->postJson('/v1/plans/pdf', ['units' => 'metric', 'timeFormat' => 'swatch', 'plan' => $plan], bearer())->assertStatus(422);
        $this->postJson('/v1/plans', planBody(['timeFormat' => 'swatch']), bearer())->assertStatus(422);
    });
});

describe('addresses', function () {
    it('carries the address of each stop through the plan', function () {
        $body = planBody();
        $body['stops'][0]['address'] = '138 Atwater Ave, Montréal, QC H4C 2H6';
        $body['stops'][1]['address'] = '   ';

        $stops = collect($this->postJson('/v1/plans', $body, bearer())->assertOk()->json('stops'))->keyBy('id');

        expect($stops['north-east']['address'])->toBe('138 Atwater Ave, Montréal, QC H4C 2H6')
            ->and($stops['south-west']['address'])->toBeNull()
            ->and($stops['north-west']['address'])->toBeNull();

        $body['stops'][0]['address'] = str_repeat('x', 241);
        $this->postJson('/v1/plans', $body, bearer())->assertStatus(422);
    });

    it('prints the address and a safe Google Maps link in the PDF', function () {
        $body = planBody();
        $body['stops'][0]['address'] = '138 Atwater Ave <b>Montréal</b>';
        $body['stops'][0]['knownFor'] = 'Farm stalls & <i>cheese</i>';
        $body['stops'][0]['tryThis'] = [['name' => 'Maple taffy', 'source' => 'reviews'], ['name' => 'Oka cheese', 'source' => 'reviews']];
        $plan = $this->postJson('/v1/plans', $body, bearer())->json();

        $html = DayPlanPdf::html(['units' => 'metric', 'plan' => $plan]);

        expect($html)->toContain('138 Atwater Ave &lt;b&gt;Montréal&lt;/b&gt;')
            ->toContain('Known for')
            ->toContain('Maple taffy · Oka cheese')
            ->toContain('praised in visitor reviews')
            ->toContain('Farm stalls &amp; &lt;i&gt;cheese&lt;/i&gt;')
            ->toContain('https://www.google.com/maps/search/?api=1&amp;query=38.709000%2C-9.128500')
            ->toContain('Open in Google Maps');

        $this->postJson('/v1/plans/pdf', ['units' => 'metric', 'plan' => $plan], bearer())->assertOk();
    });

    it('builds map links only from numbers and genuine place ids', function () {
        $at = ['location' => ['lat' => 45.4789, 'lng' => -73.5766]];

        expect(DayPlanPdf::mapsUrl($at + ['id' => 'ChIJN1t_tDeuEmsRUsoyG83frY4']))
            ->toBe('https://www.google.com/maps/search/?api=1&query=45.478900%2C-73.576600&query_place_id=ChIJN1t_tDeuEmsRUsoyG83frY4')
            ->and(DayPlanPdf::mapsUrl($at + ['id' => 'mock-market-hall']))->not->toContain('query_place_id')
            ->and(DayPlanPdf::mapsUrl($at + ['id' => 'x"><script>alert(1)</script>']))->not->toContain('script')
            ->and(DayPlanPdf::mapsUrl(['id' => 'ChIJN1t_tDeuEmsRUsoyG83frY4']))->toBeNull()
            ->and(DayPlanPdf::mapsUrl(['location' => ['lat' => 'javascript:alert(1)', 'lng' => 1]]))->toBeNull();
    });
});

it('validates try-this items passed into a plan', function () {
    $body = planBody();
    $body['stops'][0]['tryThis'] = [['name' => 'Poutine', 'source' => 'my-imagination']];
    $this->postJson('/v1/plans', $body, bearer())->assertStatus(422);

    $body['stops'][0]['tryThis'] = array_fill(0, 4, ['name' => 'Poutine', 'source' => 'reviews']);
    $this->postJson('/v1/plans', $body, bearer())->assertStatus(422);

    $body['stops'][0]['tryThis'] = [['name' => 'Poutine', 'source' => 'reviews']];
    $stop = collect($this->postJson('/v1/plans', $body, bearer())->assertOk()->json('stops'))->firstWhere('id', 'north-east');
    expect($stop['tryThis'])->toBe([['name' => 'Poutine', 'source' => 'reviews']]);
});

it('prints the copyright on the exported plan', function () {
    $plan = $this->postJson('/v1/plans', planBody(), bearer())->json();

    $html = DayPlanPdf::html(['units' => 'metric', 'plan' => $plan]);

    expect($html)->toContain('Roman Javadyan and Eugene Bednik')->toContain('All rights reserved');

    // and it survives the real render, on every page
    $pdf = $this->postJson('/v1/plans/pdf', ['units' => 'metric', 'plan' => $plan], bearer())->assertOk();
    expect(substr($pdf->getContent(), 0, 5))->toBe('%PDF-');
});
