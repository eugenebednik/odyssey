<?php

use App\Models\Trip;
use App\Models\TripBlock;
use App\Models\TripMember;
use App\Models\TripRemoval;
use App\Models\TripReport;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Testing\TestResponse;

// Reporting somebody to the organizer of a group trip, blocking them for oneself, and removing them.

uses(RefreshDatabase::class);

/** Roman's trip with Ana and Sam in it, everybody on the map. Requests by the name of whoever sends them. */
function threeInATrip(): Closure
{
    [$host, $trip, $romans] = hostedTrip();
    $code = $trip['code'];
    $people = ['Roman' => pass($host, $romans)];
    foreach (['Ana', 'Sam'] as $name) {
        $session = bearer();
        $people[$name] = pass($session, joinAs($name, $code, $session));
    }
    foreach ($people as $headers) {
        test()->putJson("/v1/trips/$code/me/position", ['lat' => 38.71, 'lng' => -9.13], $headers)->assertOk();
    }

    return fn (string $who, string $method, string $path = '', array $body = []): TestResponse => test()->json(
        $method, "/v1/trips/$code".preg_replace_callback('/\{(\w+)\}/', fn (array $m) => (string) TripMember::where('display_name', $m[1])->value('id'), $path), $body, $people[$who],
    );
}

/** What this person sees of that one. */
function seen(Closure $as, string $who, string $whom): array
{
    return collect($as($who, 'GET')->assertOk()->json('trip.members'))->firstWhere('displayName', $whom);
}

describe('reporting', function () {
    it('tells the organizer what is wrong, and nobody who said so', function () {
        $as = threeInATrip();

        $answer = $as('Ana', 'POST', '/members/{Sam}/reports', ['reason' => 'offensive'])->assertOk();
        // Whoever is not the organizer is not even told that there could be reports.
        expect($answer->getContent())->not->toContain('reports')
            ->and($as('Sam', 'GET')->getContent())->not->toContain('reports');

        expect(seen($as, 'Roman', 'Sam')['reports'])->toBe(['offensive'])
            ->and(seen($as, 'Roman', 'Ana'))->not->toHaveKey('reports')
            ->and($as('Roman', 'GET')->getContent())->not->toContain(TripReport::sole()->id);
    });

    it('counts one person once, and gives each reason once', function () {
        $as = threeInATrip();
        $as('Ana', 'POST', '/members/{Sam}/reports', ['reason' => 'other'])->assertOk();
        $as('Ana', 'POST', '/members/{Sam}/reports', ['reason' => 'unkind'])->assertOk();
        expect(TripReport::count())->toBe(1)->and(seen($as, 'Roman', 'Sam')['reports'])->toBe(['unkind']);

        $as('Roman', 'POST', '/members/{Sam}/reports', ['reason' => 'unkind'])->assertOk();
        expect(seen($as, 'Roman', 'Sam')['reports'])->toBe(['unkind']);
        $as('Roman', 'POST', '/members/{Sam}/reports', ['reason' => 'stranger'])->assertOk();
        expect(seen($as, 'Roman', 'Sam')['reports'])->toBe(['stranger', 'unkind']);
    });

    it('takes no words, nobody who is not there, and not oneself', function () {
        $as = threeInATrip();
        foreach ([[], ['reason' => 'he is rude'], ['reason' => ['unkind']]] as $body) {
            $as('Ana', 'POST', '/members/{Sam}/reports', $body)->assertStatus(422);
        }
        $as('Ana', 'POST', '/members/{Ana}/reports', ['reason' => 'other'])->assertStatus(422);
        $as('Ana', 'POST', '/members/'.fake()->uuid().'/reports', ['reason' => 'other'])->assertStatus(404)->assertJsonPath('error.code', 'not_in_trip');
        $as('Ana', 'POST', '/members/nobody/reports', ['reason' => 'other'])->assertStatus(404);
        expect(TripReport::count())->toBe(0);
    });

    it('does not reach into another trip', function () {
        $as = threeInATrip();
        $sam = TripMember::where('display_name', 'Sam')->value('id');
        $eve = signedIn('eve', 'Eve');
        $created = test()->postJson('/v1/trips', ['name' => 'Porto'], $eve)->assertCreated();
        $there = '/v1/trips/'.$created->json('trip.code').'/members/'.$sam;
        $headers = pass($eve, $created->json('tripToken'));

        test()->postJson("$there/reports", ['reason' => 'other'], $headers)->assertStatus(404);
        test()->putJson("$there/block", [], $headers)->assertStatus(404);
        $as('Ana', 'POST', '/members/{Sam}/reports', ['reason' => 'other'])->assertOk();
        test()->deleteJson("$there/reports", [], $headers)->assertOk();
        test()->deleteJson($there, [], $headers)->assertOk();
        expect(TripReport::count())->toBe(1)->and(TripMember::whereKey($sam)->exists())->toBeTrue();
    });

    it('cannot send a report about the organizer to the organizer', function () {
        $as = threeInATrip();
        $as('Ana', 'POST', '/members/{Roman}/reports', ['reason' => 'unkind'])->assertStatus(409)->assertJsonPath('error.code', 'organizer_reported');
        expect(TripReport::count())->toBe(0);
    });

    it('is over once the organizer has looked at it, and only the organizer can say so', function () {
        $as = threeInATrip();
        $as('Ana', 'POST', '/members/{Sam}/reports', ['reason' => 'other'])->assertOk();
        $as('Sam', 'DELETE', '/members/{Sam}/reports')->assertStatus(403)->assertJsonPath('error.code', 'not_the_host');
        $as('Roman', 'DELETE', '/members/{Sam}/reports')->assertOk();
        expect(TripReport::count())->toBe(0)->and(seen($as, 'Roman', 'Sam'))->not->toHaveKey('reports');
    });

    it('works for the day on the trip, until there is another one', function () {
        $as = threeInATrip();
        $as('Ana', 'POST', '/plan/reports', ['reason' => 'offensive'])->assertStatus(409)->assertJsonPath('error.code', 'no_shared_plan');

        $day = ['title' => 'A day', 'plan' => ['stops' => [['name' => 'Miradouro', 'lat' => 38.71, 'lng' => -9.13]]]];
        $as('Sam', 'PUT', '/plan', $day)->assertOk();
        foreach ([['PUT', '/plan', $day], ['DELETE', '/plan', []], ['DELETE', '/plan/reports', []]] as [$method, $path, $body]) {
            $as('Sam', 'PUT', '/plan', $day)->assertOk();
            $as('Ana', 'POST', '/plan/reports', ['reason' => 'offensive'])->assertOk()->assertJsonMissingPath('trip.sharedPlan.reports');
            $as('Roman', 'GET')->assertJsonPath('trip.sharedPlan.reports', ['offensive']);
            $as('Sam', 'DELETE', '/plan/reports')->assertStatus(403);
            $as('Roman', $method, $path, $body)->assertOk()->assertJsonMissingPath('trip.sharedPlan.reports');
            expect(TripReport::count())->toBe(0);
        }
    });
});

describe('blocking', function () {
    it('takes the two off each other\'s map, and tells only the one who did it', function () {
        $as = threeInATrip();
        $as('Ana', 'PUT', '/members/{Sam}/block')->assertOk();

        expect(seen($as, 'Ana', 'Sam'))->toMatchArray(['blocked' => true, 'sharing' => false, 'position' => null])
            ->and(seen($as, 'Sam', 'Ana'))->toMatchArray(['blocked' => false, 'sharing' => false, 'position' => null])
            // Nobody else notices.
            ->and(seen($as, 'Roman', 'Sam')['position'])->not->toBeNull()
            ->and(seen($as, 'Sam', 'Roman')['position'])->not->toBeNull()
            ->and(seen($as, 'Ana', 'Roman'))->toMatchArray(['blocked' => false, 'sharing' => true])
            // And they see themselves as they are.
            ->and(seen($as, 'Ana', 'Ana')['position'])->not->toBeNull();

        // Twice is once, and a new position changes nothing.
        $as('Ana', 'PUT', '/members/{Sam}/block')->assertOk();
        expect(TripBlock::count())->toBe(1);
        $as('Sam', 'PUT', '/me/position', ['lat' => 38.72, 'lng' => -9.14])->assertOk();
        expect(seen($as, 'Ana', 'Sam')['position'])->toBeNull();

        $as('Ana', 'DELETE', '/members/{Sam}/block')->assertOk();
        expect(seen($as, 'Ana', 'Sam')['position'])->not->toBeNull()->and(seen($as, 'Sam', 'Ana')['position'])->not->toBeNull();
    });

    it('of one is not undone by the other', function () {
        $as = threeInATrip();
        $as('Ana', 'PUT', '/members/{Sam}/block')->assertOk();
        $as('Sam', 'DELETE', '/members/{Ana}/block')->assertOk();
        expect(seen($as, 'Sam', 'Ana')['position'])->toBeNull();
        // Both: it takes both to undo it.
        $as('Sam', 'PUT', '/members/{Ana}/block')->assertOk();
        expect(seen($as, 'Ana', 'Sam')['blocked'])->toBeTrue()->and(seen($as, 'Sam', 'Ana')['blocked'])->toBeTrue();
        $as('Ana', 'DELETE', '/members/{Sam}/block')->assertOk();
        expect(seen($as, 'Ana', 'Sam'))->toMatchArray(['blocked' => false, 'position' => null]);
    });

    it('works against the organizer, and not against oneself', function () {
        $as = threeInATrip();
        $as('Ana', 'PUT', '/members/{Roman}/block')->assertOk();
        expect(seen($as, 'Roman', 'Ana')['position'])->toBeNull();
        $as('Ana', 'PUT', '/members/{Ana}/block')->assertStatus(422);
    });
});

describe('removing', function () {
    it('takes the person out at once and closes the invite', function () {
        $as = threeInATrip();
        $as('Ana', 'POST', '/members/{Sam}/reports', ['reason' => 'stranger'])->assertOk();
        $as('Sam', 'PUT', '/plan', ['title' => 'A day', 'plan' => ['stops' => [['name' => 'Miradouro', 'lat' => 38.71, 'lng' => -9.13]]]])->assertOk();
        $sam = TripMember::where('display_name', 'Sam')->value('id');

        $as('Ana', 'DELETE', '/members/{Sam}')->assertStatus(403);
        $as('Roman', 'DELETE', '/members/{Sam}')->assertOk()->assertJsonPath('trip.inviteOpen', false)
            ->assertJsonCount(2, 'trip.members')->assertJsonPath('trip.sharedPlan.setBy', TripMember::GONE);
        $as('Sam', 'GET')->assertStatus(404)->assertJsonPath('error.code', 'not_a_member');
        expect([TripMember::whereKey($sam)->exists(), TripReport::count()])->toBe([false, 0]);

        // The link lets nobody in, and does not say why. Whoever is in it stays.
        $code = Trip::sole()->code;
        test()->postJson("/v1/trips/$code/join", ['displayName' => 'Sam again'], bearer())->assertStatus(404)->assertJsonPath('error.code', 'trip_not_found');
        test()->getJson("/v1/trips/$code/open", bearer())->assertStatus(404)->assertJsonPath('error.code', 'trip_not_found');
        $as('Ana', 'GET')->assertOk()->assertJsonPath('trip.inviteOpen', false);

        // Until the organizer opens it.
        $as('Ana', 'PATCH', '', ['inviteOpen' => true])->assertStatus(403);
        $as('Roman', 'PATCH', '', ['inviteOpen' => true])->assertOk()->assertJsonPath('trip.inviteOpen', true)->assertJsonPath('trip.lastDay', null);
        joinAs('Kim', $code, bearer());
    });

    it('keeps an account out also when the invite is open again', function () {
        $as = threeInATrip();
        $code = Trip::sole()->code;
        $max = signedIn('max', 'Max');
        joinAs('Max', $code, $max);
        $as('Roman', 'DELETE', '/members/{Max}')->assertOk();
        $as('Roman', 'PATCH', '', ['inviteOpen' => true])->assertOk();

        test()->postJson("/v1/trips/$code/join", ['displayName' => 'Max'], $max)->assertStatus(404)->assertJsonPath('error.code', 'trip_not_found');
        test()->getJson("/v1/trips/$code/open", $max)->assertStatus(404);
        // What is kept for it goes with the account.
        test()->deleteJson('/v1/me', [], $max)->assertOk();
        expect(TripRemoval::count())->toBe(0);
    });

    it('is not how the organizer leaves, and does nothing to somebody who has left', function () {
        $as = threeInATrip();
        $as('Roman', 'DELETE', '/members/{Roman}')->assertStatus(422);
        $sam = TripMember::where('display_name', 'Sam')->value('id');
        $as('Sam', 'DELETE', '/me')->assertOk();
        $as('Roman', 'DELETE', "/members/$sam")->assertOk()->assertJsonCount(2, 'trip.members')->assertJsonPath('trip.inviteOpen', false);
    });
});

it('changes the last day and the invite, together or alone, and nothing when neither is there', function () {
    $as = threeInATrip();
    $as('Roman', 'PATCH', '', [])->assertStatus(422);
    $day = now('Europe/Lisbon')->addDays(3)->format('Y-m-d');
    $as('Roman', 'PATCH', '', ['lastDay' => $day, 'timeZone' => 'Europe/Lisbon', 'inviteOpen' => false])->assertOk()
        ->assertJsonPath('trip.lastDay', $day)->assertJsonPath('trip.inviteOpen', false);
    // An older app sends the day alone: the invite stays as it is.
    $as('Roman', 'PATCH', '', ['lastDay' => $day])->assertOk()->assertJsonPath('trip.inviteOpen', false);
});

it('keeps none of it once the people or the trip are gone', function () {
    $as = threeInATrip();
    $as('Ana', 'POST', '/members/{Sam}/reports', ['reason' => 'unkind'])->assertOk();
    $as('Ana', 'PUT', '/members/{Sam}/block')->assertOk();
    $as('Sam', 'PUT', '/members/{Roman}/block')->assertOk();
    // The one who reported leaves: a report nobody stands behind any more goes too.
    $as('Ana', 'DELETE', '/me')->assertOk();
    expect([TripReport::count(), TripBlock::count()])->toBe([0, 1]);
    $as('Roman', 'DELETE')->assertOk();
    expect(TripBlock::count())->toBe(0);
});
