<?php

use App\Contracts\DayPlanner;
use App\Contracts\LlmProvider;
use App\Domain\DayAdvice;
use App\Domain\LegalContent;
use App\Domain\LocalDateTime;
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

/** Swap the day planner (the LLM side) and rebuild the service around it. */
function usePlanner(DayPlanner $planner): void
{
    app()->instance(DayPlanService::class, new DayPlanService($planner, new EstimatedTravel, new HeuristicLlm, new EstimatedTravel));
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
