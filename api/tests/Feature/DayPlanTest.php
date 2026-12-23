<?php

use App\Contracts\DayPlanner;
use App\Contracts\LlmProvider;
use App\Contracts\RoutePlanner;
use App\Domain\DayAdvice;
use App\Domain\LegalContent;
use App\Domain\LocalDateTime;
use App\Domain\OpeningHours;
use App\Exceptions\UpstreamException;
use App\Integrations\Mock\EstimatedTravel;
use App\Integrations\Mock\HeuristicLlm;
use App\Services\DayPlanPdf;
use App\Services\DayPlanService;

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
    app()->instance(DayPlanService::class, new DayPlanService($planner, $router, new HeuristicLlm, new EstimatedTravel));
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
            'arrive', 'depart', 'waitMinutes', 'dwellMinutes', 'note', 'warning']],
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

describe('opening hours', function () {
    it('counts a wait once: arrive is when the doors open', function () {
        $plan = planFromSearch('2026-09-20T14:00', [['hungry', 'Trattoria Lume'], ['hungry', 'Nordic Kitchen']], ['timeFormat' => '12h']);
        [$lunch, $dinner] = $plan['stops'];

        expectTimelineToAddUp($plan);
        expect($dinner['name'])->toBe('Nordic Kitchen')                 // opens at 17:00
            ->and($dinner['arrive'])->toBe('17:00')
            ->and($dinner['waitMinutes'])->toBe(1020 - minuteOf($lunch['depart']) - $dinner['travelMinutes'])
            ->and($dinner['warning'])->toBe('Opens at 5:00 PM — you will wait about '.$dinner['waitMinutes'].' min.');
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
            ->and($cut['warning'])->toBe("Closes at $closes, so this visit is cut to {$cut['dwellMinutes']} min.")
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
        $body['stops'][1]['hours'] = $hours;

        $plan = $this->postJson('/v1/plans', $body, bearer())->assertOk()->json();
        $last = $plan['stops'][1];

        expectTimelineToAddUp($plan);
        expect($last['dwellMinutes'])->toBeLessThan(40)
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

    it('says both when a place opens late and closes early', function () {
        $plan = $this->postJson('/v1/plans', planBody(['timeFormat' => '12h', 'stops' => [
            planStop('square', 38.7003, -9.1400, ['kind' => 'Landmark', 'hours' => ['alwaysOpen' => true]]),
            planStop('chapel', 38.7004, -9.1400, ['hours' => ['today' => [['open' => '12:00', 'close' => '13:00']]]]),
        ]]), bearer())->assertOk()->json();

        expectTimelineToAddUp($plan);
        $chapel = $plan['stops'][1];
        expect($chapel['id'])->toBe('chapel')
            ->and($chapel['warning'])->toBe("Opens at 12:00 PM — you will wait about {$chapel['waitMinutes']} min. Closes at 1:00 PM, so this visit is cut to 60 min.");
    });

    it('prints the cut visit and the time to leave in the PDF', function () {
        $plan = planFromSearch('2026-09-20T07:10', [['museums', 'City Museum of Art'], ['hungry', 'Market Hall'], ['hungry', 'Nordic Kitchen']], ['timeFormat' => '12h']);
        $late = planFromSearch('2026-09-20T16:45', [['museums', 'City Museum of Art'], ['museums', 'Museum of Design']], ['timeFormat' => '12h']);
        $html = fn (array $plan) => view('day-plan-pdf', [
            'plan' => $plan, 'locationLabel' => null,
            'distance' => fn (int $m) => DayPlanPdf::distance($m, 'metric'),
            'duration' => fn (int $m) => DayPlanPdf::duration($m),
            'clock' => fn (string $t) => DayPlanPdf::clock($t, '12h'),
            'mapsUrl' => fn (array $stop) => DayPlanPdf::mapsUrl($stop),
            'copyright' => LegalContent::toArray()['copyright'],
        ])->render();

        expect($plan['startTime'])->not->toBe('07:10')
            ->and($html($plan))->toContain(DayPlanPdf::clock($plan['startTime'], '12h').' →')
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

        $html = view('day-plan-pdf', [
            'plan' => $body['plan'], 'locationLabel' => 'Lisbon',
            'distance' => fn (int $m) => DayPlanPdf::distance($m, 'imperial'),
            'duration' => fn (int $m) => DayPlanPdf::duration($m),
            'clock' => fn (string $t) => DayPlanPdf::clock($t, '24h'),
            'mapsUrl' => fn (array $stop) => DayPlanPdf::mapsUrl($stop),
            'copyright' => LegalContent::toArray()['copyright'],
        ])->render();

        expect($html)->toContain('&lt;script&gt;alert(1)&lt;/script&gt; &amp; Sons')
            ->not->toContain('<script>alert')
            ->toContain('Your day around Lisbon')
            ->toContain(' mi')
            ->toContain('home by '.$body['plan']['returnLeg']['arrive']);

        foreach ($body['plan']['stops'] as $stop) {
            expect($html)->toContain($stop['arrive'].' – '.$stop['depart']);
        }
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
        'one stop' => [function (&$b) {
            $b['plan']['stops'] = [$b['plan']['stops'][0]];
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
        $html = view('day-plan-pdf', [
            'plan' => $plan, 'locationLabel' => null,
            'distance' => fn (int $m) => DayPlanPdf::distance($m, 'metric'),
            'duration' => fn (int $m) => DayPlanPdf::duration($m),
            'clock' => fn (string $t) => DayPlanPdf::clock($t, '12h'),
            'mapsUrl' => fn (array $stop) => DayPlanPdf::mapsUrl($stop),
            'copyright' => LegalContent::toArray()['copyright'],
        ])->render();

        expect($html)->toContain('10:00 AM →')->not->toContain($plan['stops'][0]['arrive'].' –');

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

        $html = view('day-plan-pdf', [
            'plan' => $plan, 'locationLabel' => null,
            'distance' => fn (int $m) => DayPlanPdf::distance($m, 'metric'),
            'duration' => fn (int $m) => DayPlanPdf::duration($m),
            'clock' => fn (string $t) => DayPlanPdf::clock($t, '24h'),
            'mapsUrl' => fn (array $stop) => DayPlanPdf::mapsUrl($stop),
            'copyright' => LegalContent::toArray()['copyright'],
        ])->render();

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

    $html = view('day-plan-pdf', [
        'plan' => $plan, 'locationLabel' => null,
        'distance' => fn (int $m) => DayPlanPdf::distance($m, 'metric'),
        'duration' => fn (int $m) => DayPlanPdf::duration($m),
        'clock' => fn (string $t) => DayPlanPdf::clock($t, '24h'),
        'mapsUrl' => fn (array $stop) => DayPlanPdf::mapsUrl($stop),
        'copyright' => LegalContent::toArray()['copyright'],
    ])->render();

    expect($html)->toContain('Roman Javadyan and Eugene Bednik')->toContain('All rights reserved');

    // and it survives the real render, on every page
    $pdf = $this->postJson('/v1/plans/pdf', ['units' => 'metric', 'plan' => $plan], bearer())->assertOk();
    expect(substr($pdf->getContent(), 0, 5))->toBe('%PDF-');
});
