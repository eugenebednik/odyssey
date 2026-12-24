<?php

use App\Models\SharedPlan;
use Carbon\CarbonImmutable;
use Illuminate\Foundation\Testing\RefreshDatabase;

uses(RefreshDatabase::class);

function sharedPlanBody(array $plan = []): array
{
    return [
        'title' => 'Museums · Sat 19 Dec',
        'plan' => array_merge([
            'date' => '2026-12-19',
            'mode' => 'walk',
            'stops' => [
                ['name' => 'Museu do Fado', 'kind' => 'Museum', 'lat' => 38.7118, 'lng' => -9.1264, 'arrive' => '10:00', 'depart' => '11:15'],
                ['name' => 'Ponto Final', 'lat' => 38.6890, 'lng' => -9.1720],
            ],
        ], $plan),
    ];
}

it('makes a link without an account and hands the plan back from it', function () {
    $made = test()->postJson('/v1/plans/shared', sharedPlanBody(), bearer())->assertCreated();

    $id = $made->json('sharedPlan.id');
    expect($id)->toMatch('/^[23456789ABCDEFGHJKMNPQRSTVWXYZ]{10}$/')
        ->and($made->json('sharedPlan.shareUrl'))->toEndWith('/p/'.$id)
        ->and($made->json('sharedPlan.plan'))->toBeNull(); // the sharer already has it

    $opened = test()->getJson('/v1/plans/shared/'.$id, bearer())->assertOk();
    expect($opened->json('sharedPlan.title'))->toBe('Museums · Sat 19 Dec')
        ->and($opened->json('sharedPlan.plan.date'))->toBe('2026-12-19')
        ->and($opened->json('sharedPlan.plan.mode'))->toBe('walk')
        ->and($opened->json('sharedPlan.plan.stops'))->toHaveCount(2)
        ->and($opened->json('sharedPlan.plan.stops.0'))->toBe([
            'name' => 'Museu do Fado', 'lat' => 38.7118, 'lng' => -9.1264,
            'kind' => 'Museum', 'arrive' => '10:00', 'depart' => '11:15',
        ]);
});

// The thing a plan link must never carry: where the sharer was standing. A plan is a loop from
// there, so its origin, its route and its return leg all give it away.
it('keeps only the listed fields, so a starting point posted with the plan is dropped', function () {
    $body = sharedPlanBody([
        'origin' => ['lat' => 38.7223, 'lng' => -9.1393],
        'route' => ['encodedPolyline' => 'ki}tGvdmc'],
        'returnLeg' => ['minutes' => 12],
    ]);
    $body['plan']['stops'][0]['legFromPrevious'] = ['from' => ['lat' => 38.7223, 'lng' => -9.1393]];

    $id = test()->postJson('/v1/plans/shared', $body, bearer())->json('sharedPlan.id');
    $stored = SharedPlan::findOrFail($id)->payload;

    expect(array_keys($stored))->toEqualCanonicalizing(['date', 'mode', 'stops'])
        ->and(array_keys($stored['stops'][0]))->toEqualCanonicalizing(['name', 'kind', 'lat', 'lng', 'arrive', 'depart'])
        ->and(json_encode($stored))->not->toContain('38.7223');
});

// The clients read the times of a link as climbing from 00:00 of its date.
it('dates a day that sets off shortly before midnight by its first stop, and does not keep when it sets off', function (?string $startTime, array $first, string $date) {
    $body = sharedPlanBody(['date' => '2026-12-31', 'startTime' => $startTime, 'stops' => [
        $first + ['name' => 'First bar', 'lat' => 40.72, 'lng' => -74.0],
        ['name' => 'Last bar', 'lat' => 40.73, 'lng' => -74.0, 'arrive' => '01:15', 'depart' => '02:15'],
    ]]);

    $id = test()->postJson('/v1/plans/shared', $body, bearer())->assertCreated()->json('sharedPlan.id');

    $plan = test()->getJson('/v1/plans/shared/'.$id, bearer())->assertOk()->json('sharedPlan.plan');
    expect($plan['date'])->toBe($date)->and($plan)->not->toHaveKey('startTime');
})->with([
    'sets off at 23:55, there at 00:05' => ['23:55', ['arrive' => '00:05', 'depart' => '01:05'], '2027-01-01'],
    'only the end of the first stop is known' => ['23:55', ['depart' => '01:05'], '2027-01-01'],
    'there before midnight' => ['23:30', ['arrive' => '23:45', 'depart' => '01:05'], '2026-12-31'],
    'no times at the first stop' => ['23:55', [], '2026-12-31'],
    'an app that does not say when it sets off' => [null, ['arrive' => '00:05', 'depart' => '01:05'], '2026-12-31'],
]);

it('turns down a plan with no stops or with nonsense in it', function (array $plan) {
    test()->postJson('/v1/plans/shared', ['title' => 'x', 'plan' => $plan], bearer())->assertStatus(422);
})->with([
    'no stops' => [['stops' => []]],
    'no coordinates' => [['stops' => [['name' => 'Somewhere']]]],
    'a latitude off the planet' => [['stops' => [['name' => 'x', 'lat' => 91, 'lng' => 0]]]],
    'a time that is not a time' => [['stops' => [['name' => 'x', 'lat' => 1, 'lng' => 1, 'arrive' => 'noon']]]],
    'a start that is not a time' => [['startTime' => 'late', 'stops' => [['name' => 'x', 'lat' => 1, 'lng' => 1]]]],
    'an unknown mode' => [['mode' => 'teleport', 'stops' => [['name' => 'x', 'lat' => 1, 'lng' => 1]]]],
    'too many stops' => [['stops' => array_fill(0, 26, ['name' => 'x', 'lat' => 1, 'lng' => 1])]],
]);

it('answers an expired link exactly like one that never existed', function () {
    $id = test()->postJson('/v1/plans/shared', sharedPlanBody(), bearer())->json('sharedPlan.id');

    CarbonImmutable::setTestNow(CarbonImmutable::now()->addDays(31));

    $expired = test()->getJson('/v1/plans/shared/'.$id, bearer())->assertStatus(404);
    $unknown = test()->getJson('/v1/plans/shared/ABCDEFGHJK', bearer())->assertStatus(404);
    $garbage = test()->getJson('/v1/plans/shared/not-a-code', bearer())->assertStatus(404);

    expect($expired->json('error'))->toBe($unknown->json('error'))
        ->and($garbage->json('error.code'))->toBe('shared_plan_not_found');

    CarbonImmutable::setTestNow();
});

it('deletes links past their 30 days and keeps the rest', function () {
    $old = test()->postJson('/v1/plans/shared', sharedPlanBody(), bearer())->json('sharedPlan.id');
    CarbonImmutable::setTestNow(CarbonImmutable::now()->addDays(20));
    $recent = test()->postJson('/v1/plans/shared', sharedPlanBody(), bearer())->json('sharedPlan.id');
    CarbonImmutable::setTestNow(CarbonImmutable::now()->addDays(11));

    test()->artisan('plans:prune-shared')->assertSuccessful();

    expect(SharedPlan::find($old))->toBeNull()
        ->and(SharedPlan::find($recent))->not->toBeNull();

    CarbonImmutable::setTestNow();
});

it('needs a session, like every other call', function () {
    test()->postJson('/v1/plans/shared', sharedPlanBody())->assertStatus(401);
});

it('says in the privacy policy what a shared link keeps and for how long', function () {
    $policy = json_encode(test()->getJson('/v1/legal')->json());

    expect($policy)->toContain('Plans you share as a link')
        ->and($policy)->toContain('30 days after you share it');
});
