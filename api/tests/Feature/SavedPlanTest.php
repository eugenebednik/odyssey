<?php

use App\Models\SavedPlan;
use Illuminate\Foundation\Testing\RefreshDatabase;

uses(RefreshDatabase::class);

function savedPlanBody(string $title = 'Saturday in Alfama'): array
{
    return [
        'title' => $title,
        'plan' => ['stops' => [
            ['name' => 'Museu do Fado', 'lat' => 38.7118, 'lng' => -9.1264],
            ['name' => 'Ponto Final', 'lat' => 38.6890, 'lng' => -9.1720],
        ]],
    ];
}

it('will not save a plan for someone who is not signed in', function () {
    test()->postJson('/v1/plans/saved', savedPlanBody(), bearer())
        ->assertStatus(401)
        ->assertJsonPath('error.code', 'sign_in_required');
});

it('keeps a plan and hands it back', function () {
    $me = signedIn();

    test()->postJson('/v1/plans/saved', savedPlanBody(), $me)->assertCreated();
    $listed = test()->getJson('/v1/plans/saved', $me)->assertOk();

    expect($listed->json('plans'))->toHaveCount(1)
        ->and($listed->json('plans.0.title'))->toBe('Saturday in Alfama')
        ->and($listed->json('plans.0.plan.stops'))->toHaveCount(2);
});

it('shows each account only its own plans', function () {
    $roman = signedIn('roman', 'Roman');
    $eugene = signedIn('eugene', 'Eugene');

    test()->postJson('/v1/plans/saved', savedPlanBody('Roman only'), $roman)->assertCreated();

    expect(test()->getJson('/v1/plans/saved', $eugene)->json('plans'))->toBe([]);
});

it('will not let one account delete another account\'s plan', function () {
    $roman = signedIn('roman', 'Roman');
    $eugene = signedIn('eugene', 'Eugene');
    $id = test()->postJson('/v1/plans/saved', savedPlanBody(), $roman)->json('plan.id');

    // Answers "not found" rather than "forbidden", which would confirm the id is real.
    test()->deleteJson('/v1/plans/saved/'.$id, [], $eugene)
        ->assertStatus(404)
        ->assertJsonPath('error.code', 'plan_not_found');

    expect(SavedPlan::count())->toBe(1);
});

it('deletes a plan the owner asks to remove', function () {
    $me = signedIn();
    $id = test()->postJson('/v1/plans/saved', savedPlanBody(), $me)->json('plan.id');

    test()->deleteJson('/v1/plans/saved/'.$id, [], $me)->assertOk();

    expect(SavedPlan::count())->toBe(0);
});

it('rejects a plan with no stops, or with coordinates that are not coordinates', function () {
    $me = signedIn();

    test()->postJson('/v1/plans/saved', ['title' => 'Empty', 'plan' => ['stops' => []]], $me)->assertStatus(422);
    test()->postJson('/v1/plans/saved', [
        'title' => 'Bad', 'plan' => ['stops' => [['name' => 'X', 'lat' => 200, 'lng' => 0]]],
    ], $me)->assertStatus(422);
});
