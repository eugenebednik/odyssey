<?php

use App\Models\SavedPlan;
use App\Models\User;
use Illuminate\Foundation\Testing\RefreshDatabase;

uses(RefreshDatabase::class);

/** A day as it was kept in an account before December 2026. */
function savedDay(string $title = 'Saturday in Alfama', string $of = 'roman'): SavedPlan
{
    return SavedPlan::create(['user_id' => User::firstWhere('provider_subject', $of)->id, 'title' => $title, 'payload' => ['stops' => [
        ['name' => 'Museu do Fado', 'lat' => 38.7118, 'lng' => -9.1264],
        ['name' => 'Ponto Final', 'lat' => 38.6890, 'lng' => -9.1720],
    ]]]);
}

it('keeps no new days, and says what to do instead', function () {
    test()->postJson('/v1/plans/saved', ['title' => 'Saturday', 'plan' => ['stops' => [['name' => 'X', 'lat' => 38.7, 'lng' => -9.1]]]], signedIn())
        ->assertStatus(410)
        ->assertJsonPath('error.code', 'saving_ended')
        ->assertJsonPath('error.message', 'Days are no longer kept in your account. Send yours as a link instead.');

    expect(SavedPlan::count())->toBe(0);
});

it('needs an account', function () {
    test()->getJson('/v1/plans/saved', bearer())
        ->assertStatus(401)
        ->assertJsonPath('error.code', 'sign_in_required');
});

it('still hands back the ones that were kept', function () {
    $me = signedIn();

    savedDay();
    $listed = test()->getJson('/v1/plans/saved', $me)->assertOk();

    expect($listed->json('plans'))->toHaveCount(1)
        ->and($listed->json('plans.0.title'))->toBe('Saturday in Alfama')
        ->and($listed->json('plans.0.plan.stops'))->toHaveCount(2);
});

it('shows each account only its own plans', function () {
    signedIn('roman', 'Roman');
    $eugene = signedIn('eugene', 'Eugene');

    savedDay('Roman only');

    expect(test()->getJson('/v1/plans/saved', $eugene)->json('plans'))->toBe([]);
});

it('will not let one account delete another account\'s plan', function () {
    signedIn('roman', 'Roman');
    $eugene = signedIn('eugene', 'Eugene');
    $id = savedDay()->id;

    // Answers "not found" rather than "forbidden", which would confirm the id is real.
    test()->deleteJson('/v1/plans/saved/'.$id, [], $eugene)
        ->assertStatus(404)
        ->assertJsonPath('error.code', 'plan_not_found');

    expect(SavedPlan::count())->toBe(1);
});

it('deletes a plan the owner asks to remove', function () {
    $me = signedIn();
    $id = savedDay()->id;

    test()->deleteJson('/v1/plans/saved/'.$id, [], $me)->assertOk();

    expect(SavedPlan::count())->toBe(0);
});
