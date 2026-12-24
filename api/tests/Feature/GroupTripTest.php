<?php

use App\Integrations\Mock\MockIdentity;
use App\Models\SavedPlan;
use App\Models\Trip;
use App\Models\TripMember;
use App\Models\User;
use App\Services\AccountService;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Log\Events\MessageLogged;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Log;
use Illuminate\Support\Facades\Route;
use Illuminate\Testing\TestResponse;

uses(RefreshDatabase::class);

describe('hosting', function () {
    it('needs an account, not just a session', function () {
        test()->postJson('/v1/trips', ['name' => 'Lisbon'], bearer())
            ->assertStatus(401)
            ->assertJsonPath('error.code', 'sign_in_required');
    });

    it('hands back a share link and a code that is safe to read aloud', function () {
        [, $trip] = hostedTrip();

        expect($trip['code'])->toMatch('/^[23456789ABCDEFGHJKMNPQRSTVWXYZ]{8}$/')
            ->and($trip['shareUrl'])->toEndWith('/t/'.$trip['code'])
            ->and($trip['youAreHost'])->toBeTrue()
            // The host is in the list but not on the map: hosting is not consent to be tracked.
            ->and($trip['members'])->toHaveCount(1)
            ->and($trip['members'][0]['sharing'])->toBeFalse()
            ->and($trip['members'][0]['position'])->toBeNull();
    });

    it('expires thirty days out, and the link dies with it', function () {
        [$host, $trip, $tripToken] = hostedTrip();

        expect(now()->diffInDays(Trip::first()->expires_at))->toEqualWithDelta(30, 1);

        test()->travel(31)->days();

        // A fresh session, because the old one expired along the way. The trip is gone on its
        // own account, not because the caller's token lapsed.
        expect($host)->toBeArray();
        test()->getJson('/v1/trips/'.$trip['code'], pass([], $tripToken))
            ->assertStatus(404)
            ->assertJsonPath('error.code', 'trip_not_found');
    });

    it('lets only the host end the trip', function () {
        [, $trip, $hostToken] = hostedTrip();
        $guest = bearer();
        $guestToken = test()->postJson('/v1/trips/'.$trip['code'].'/join', ['displayName' => 'Eugene'], $guest)
            ->json('tripToken');

        test()->deleteJson('/v1/trips/'.$trip['code'], [], pass($guest, $guestToken))
            ->assertStatus(403)
            ->assertJsonPath('error.code', 'not_the_host');

        test()->deleteJson('/v1/trips/'.$trip['code'], [], pass([], $hostToken))->assertOk();

        expect(Trip::count())->toBe(0)->and(TripMember::count())->toBe(0);
    });
});

describe('joining', function () {
    it('works from the link alone, with no account', function () {
        [, $trip] = hostedTrip();

        $joined = test()->postJson('/v1/trips/'.$trip['code'].'/join', ['displayName' => 'Eugene'], bearer())
            ->assertCreated();

        expect($joined->json('trip.members'))->toHaveCount(2)
            ->and($joined->json('tripToken'))->toBeString()
            // Joining is not sharing. Two separate decisions, in that order.
            ->and($joined->json('trip.members.1.sharing'))->toBeFalse()
            ->and($joined->json('trip.members.1.position'))->toBeNull();
    });

    it('accepts a code the way a person retypes it', function () {
        [, $trip] = hostedTrip();
        $typed = strtolower(implode('-', str_split($trip['code'], 4)));

        test()->postJson('/v1/trips/'.$typed.'/join', ['displayName' => 'Eugene'], bearer())->assertCreated();
    });

    it('does not make a second pin out of someone who signs in and rejoins', function () {
        [, $trip] = hostedTrip();
        $guest = signedIn('eugene', 'Eugene');

        test()->postJson('/v1/trips/'.$trip['code'].'/join', ['displayName' => 'Eugene'], $guest)->assertCreated();
        $again = test()->postJson('/v1/trips/'.$trip['code'].'/join', ['displayName' => 'Eugene'], $guest)->assertCreated();

        expect($again->json('trip.members'))->toHaveCount(2);
    });

    it('turns an unknown or expired code away without confirming it ever existed', function () {
        test()->postJson('/v1/trips/ZZZZZZZZ/join', ['displayName' => 'Eugene'], bearer())
            ->assertStatus(404)
            ->assertJsonPath('error.code', 'trip_not_found');
    });
});

describe('positions', function () {
    it('shows a pin to the rest of the trip once someone opts in', function () {
        [$host, $trip, $hostToken] = hostedTrip();
        $guest = bearer();
        $guestToken = test()->postJson('/v1/trips/'.$trip['code'].'/join', ['displayName' => 'Eugene'], $guest)
            ->json('tripToken');

        test()->putJson('/v1/trips/'.$trip['code'].'/me/position', [
            'lat' => 38.7118, 'lng' => -9.13, 'accuracyM' => 12,
        ], pass($guest, $guestToken))->assertOk();

        $seen = test()->getJson('/v1/trips/'.$trip['code'], pass($host, $hostToken))->assertOk();
        $eugene = collect($seen->json('trip.members'))->firstWhere('displayName', 'Eugene');

        expect($eugene['sharing'])->toBeTrue()
            ->and($eugene['position']['lat'])->toBe(38.7118)
            ->and($eugene['position']['lng'])->toBe(-9.13)
            ->and($eugene['position']['accuracyM'])->toBe(12);
    });

    it('keeps one position per person however many times they ping', function () {
        [, $trip, $hostToken] = hostedTrip();

        foreach ([[38.71, -9.13], [38.72, -9.14], [38.73, -9.15]] as [$lat, $lng]) {
            test()->putJson('/v1/trips/'.$trip['code'].'/me/position', ['lat' => $lat, 'lng' => $lng], pass([], $hostToken))
                ->assertOk();
        }

        // Three pings, one row, one position — the first two are not anywhere.
        expect(TripMember::count())->toBe(1)
            ->and(TripMember::first()->latitude)->toBe(38.73);
    });

    it('erases the position when someone withdraws, and keeps them in the trip', function () {
        [, $trip, $hostToken] = hostedTrip();
        test()->putJson('/v1/trips/'.$trip['code'].'/me/position', ['lat' => 38.71, 'lng' => -9.13], pass([], $hostToken));

        $after = test()->deleteJson('/v1/trips/'.$trip['code'].'/me/position', [], pass([], $hostToken))->assertOk();

        expect($after->json('trip.members.0.sharing'))->toBeFalse()
            ->and($after->json('trip.members.0.position'))->toBeNull()
            ->and($after->json('trip.members'))->toHaveCount(1)
            ->and(TripMember::first()->latitude)->toBeNull();
    });

    it('stops showing a pin once the phone has gone quiet', function () {
        [, $trip, $hostToken] = hostedTrip();
        test()->putJson('/v1/trips/'.$trip['code'].'/me/position', ['lat' => 38.71, 'lng' => -9.13], pass([], $hostToken));

        // A pin left where someone used to be sends the group to the wrong place.
        test()->travel(config('odyssey.trips.position_max_age_seconds') + 60)->seconds();

        $seen = test()->getJson('/v1/trips/'.$trip['code'], pass([], $hostToken))->assertOk();
        expect($seen->json('trip.members.0.position'))->toBeNull();
    });

    it('takes the position with the person when they leave', function () {
        [$host, $trip, $hostToken] = hostedTrip();
        $guest = bearer();
        $guestToken = test()->postJson('/v1/trips/'.$trip['code'].'/join', ['displayName' => 'Eugene'], $guest)->json('tripToken');
        test()->putJson('/v1/trips/'.$trip['code'].'/me/position', ['lat' => 38.71, 'lng' => -9.13], pass($guest, $guestToken));

        test()->deleteJson('/v1/trips/'.$trip['code'].'/me', [], pass($guest, $guestToken))->assertOk();

        $seen = test()->getJson('/v1/trips/'.$trip['code'], pass($host, $hostToken))->assertOk();
        expect($seen->json('trip.members'))->toHaveCount(1)
            ->and(TripMember::where('display_name', 'Eugene')->exists())->toBeFalse();
    });

    it('rejects coordinates that are not coordinates', function () {
        [, $trip, $hostToken] = hostedTrip();

        test()->putJson('/v1/trips/'.$trip['code'].'/me/position', ['lat' => 91, 'lng' => -9.13], pass([], $hostToken))
            ->assertStatus(422);
    });
});

describe('trip passes', function () {
    it('will not open a trip without one', function () {
        [$host, $trip] = hostedTrip();

        test()->getJson('/v1/trips/'.$trip['code'], $host)
            ->assertStatus(401)
            ->assertJsonPath('error.code', 'not_a_member');
    });

    it('will not carry a pass from one trip to another', function () {
        [$host, $first, $firstToken] = hostedTrip('Lisbon');
        $second = test()->postJson('/v1/trips', ['name' => 'Porto'], signedIn('other', 'Other'))->json('trip');

        test()->getJson('/v1/trips/'.$second['code'], pass($host, $firstToken))
            ->assertStatus(401)
            ->assertJsonPath('error.code', 'not_a_member');

        expect($first['code'])->not->toBe($second['code']);
    });

    // Both token kinds are signed with the same secret, so only the `typ` claim tells them
    // apart. Without it either would be accepted in the other's place.
    it('is not a session token, and a session token is not a pass', function () {
        [, $trip, $tripToken] = hostedTrip();

        test()->getJson('/v1/trips/'.$trip['code'], ['Authorization' => "Bearer $tripToken", 'X-Trip-Token' => $tripToken])
            ->assertStatus(401)
            ->assertJsonPath('error.code', 'unauthenticated');

        $session = test()->postJson('/v1/session', ['client' => 'web'])->json('token');
        test()->getJson('/v1/trips/'.$trip['code'], ['Authorization' => "Bearer $session", 'X-Trip-Token' => $session])
            ->assertStatus(401)
            ->assertJsonPath('error.code', 'not_a_member');
    });
});

describe('accounts', function () {
    it('recognises the same person on their next sign-in rather than making a second account', function () {
        signedIn('roman', 'Roman');
        signedIn('roman', 'Roman');

        expect(User::count())->toBe(1);
    });

    it('stores no password, because there is never one to store', function () {
        signedIn();

        expect(Schema::hasColumn('users', 'password'))->toBeFalse()
            ->and(User::first()->email)->toBe('roman@example.com');
    });

    it('erases everything the account touched when it is deleted', function () {
        [$host, $trip] = hostedTrip();
        test()->postJson('/v1/trips/'.$trip['code'].'/join', ['displayName' => 'Eugene'], bearer());
        SavedPlan::create(['user_id' => User::first()->id, 'title' => 'Saturday', 'payload' => []]);

        test()->deleteJson('/v1/me', [], $host)->assertOk();

        expect(User::count())->toBe(0)
            ->and(Trip::count())->toBe(0)
            ->and(TripMember::count())->toBe(0)
            ->and(SavedPlan::count())->toBe(0);
    });

    it('takes them out of the trips they joined, name and last position too', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        $ana = signedIn('ana', 'Ana');
        $anaPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $ana)->assertCreated()->json('tripToken');
        test()->putJson("/v1/trips/{$trip['code']}/me/position", ['lat' => 38.71, 'lng' => -9.13], pass($ana, $anaPass))->assertOk();
        // Somebody without an account stays.
        test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Eugene'], bearer())->assertCreated();

        test()->deleteJson('/v1/me', [], $ana)->assertOk();

        $members = test()->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))->assertOk()->json('trip.members');
        expect(array_column($members, 'displayName'))->toBe(['Roman', 'Eugene'])
            ->and(TripMember::whereNotNull('latitude')->count())->toBe(0);
    });

    it('takes their name off a day they added, and leaves the day to the others', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        $ana = signedIn('ana', 'Ana');
        test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $ana)->assertCreated();
        Trip::where('code', $trip['code'])->first()->forceFill(['shared_plan' => ['stops' => []], 'shared_plan_title' => 'Saturday', 'shared_plan_set_by' => 'Ana', 'shared_plan_set_at' => now()])->save();

        test()->deleteJson('/v1/me', [], $ana)->assertOk();

        test()->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))->assertOk()
            ->assertJsonPath('trip.sharedPlan.title', 'Saturday')
            ->assertJsonPath('trip.sharedPlan.setBy', 'someone who left');
    });

    it('leaves the name on a day that somebody else added', function (string $setBy, bool $another) {
        [$host, $trip, $hostPass] = hostedTrip();
        $ana = signedIn('ana', 'Ana');
        test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $ana)->assertCreated();
        if ($another) {
            test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], bearer())->assertCreated();
        }
        Trip::where('code', $trip['code'])->first()->forceFill(['shared_plan' => ['stops' => []], 'shared_plan_title' => 'Saturday', 'shared_plan_set_by' => $setBy, 'shared_plan_set_at' => now()])->save();

        test()->deleteJson('/v1/me', [], $ana)->assertOk();

        test()->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))->assertOk()->assertJsonPath('trip.sharedPlan.setBy', $setBy);
    })->with(['the host' => ['Roman', false], 'another Ana who is still there' => ['Ana', true]]);

    it('refuses a token whose account has since been deleted', function () {
        $host = signedIn();
        test()->deleteJson('/v1/me', [], $host)->assertOk();

        test()->getJson('/v1/me', $host)
            ->assertStatus(401)
            ->assertJsonPath('error.code', 'sign_in_required');
    });

    it('turns away a handmade identity token', function () {
        test()->postJson('/v1/auth/sign-in', ['provider' => 'apple', 'idToken' => 'not-a-real-token'], bearer())
            ->assertStatus(401)
            ->assertJsonPath('error.code', 'identity_rejected');
    });
});

describe('which sign-in providers are on offer', function () {
    it('tells the client at session time, so it never offers a button that cannot work', function () {
        app()->instance(AccountService::class, new AccountService([
            'google' => new MockIdentity('google'),
        ]));

        test()->postJson('/v1/session', ['client' => 'web'])
            ->assertCreated()
            ->assertJsonPath('signInProviders', ['google']);
    });

    it('offers none when neither is configured', function () {
        app()->instance(AccountService::class, new AccountService([]));

        test()->postJson('/v1/session', ['client' => 'web'])
            ->assertCreated()
            ->assertJsonPath('signInProviders', []);
    });
});

describe('when sign-in is not configured', function () {
    it('says so, rather than bringing the rest of Odyssey down with it', function () {
        // Planning needs no account, so an unconfigured provider must not be a fatal error:
        // in production that would take the whole API down for everyone.
        app()->instance(AccountService::class, new AccountService([]));

        test()->postJson('/v1/auth/sign-in', ['provider' => 'apple', 'idToken' => 'mock:x'], bearer())
            ->assertStatus(503)
            ->assertJsonPath('error.code', 'sign_in_unavailable');

        // Everything that does not need an account still works.
        test()->postJson('/v1/context', [
            'location' => ['lat' => 38.7118, 'lng' => -9.13], 'localTime' => '2026-09-20T14:20',
        ], bearer())->assertOk();
    });
});

describe('the plan a trip is sharing', function () {
    function planBodyFor(string $title = 'Saturday in Montréal'): array
    {
        return ['title' => $title, 'plan' => ['stops' => [
            ['name' => 'Montreal Museum of Fine Arts', 'lat' => 45.4986, 'lng' => -73.5795],
            ['name' => 'Mount Royal', 'lat' => 45.5048, 'lng' => -73.5878],
        ]]];
    }

    it('shows everyone in the trip the same plan', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        $guest = bearer();
        $guestPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $guest)
            ->assertCreated()->json('tripToken');

        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor(), pass($host, $hostPass))
            ->assertOk()
            ->assertJsonPath('trip.sharedPlan.title', 'Saturday in Montréal')
            ->assertJsonPath('trip.sharedPlan.setBy', 'Roman');

        // The guest sees it without having been told anything separately.
        test()->getJson("/v1/trips/{$trip['code']}", pass($guest, $guestPass))
            ->assertOk()
            ->assertJsonPath('trip.sharedPlan.title', 'Saturday in Montréal')
            ->assertJsonPath('trip.sharedPlan.plan.stops.1.name', 'Mount Royal');
    });

    it('holds one plan: a second replaces the first', function () {
        // A group goes to one place at a time. Two plans on a trip is two groups.
        [$host, $trip, $hostPass] = hostedTrip();

        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor(), pass($host, $hostPass))->assertOk();
        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor('Sunday instead'), pass($host, $hostPass))
            ->assertOk()
            ->assertJsonPath('trip.sharedPlan.title', 'Sunday instead')
            ->assertJsonPath('trip.sharedPlan.plan.stops.0.name', 'Montreal Museum of Fine Arts');
    });

    it('lets any member set it, and says who did', function () {
        // Not host-only: a plan nobody but the host can change is a plan nobody else can fix.
        // The name is what makes a surprise change answerable.
        [, $trip] = hostedTrip();
        $guest = bearer();
        $guestPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $guest)
            ->assertCreated()->json('tripToken');

        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor(), pass($guest, $guestPass))
            ->assertOk()
            ->assertJsonPath('trip.sharedPlan.setBy', 'Ana');
    });

    it('keeps the name of whoever planned it after they leave', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        $guest = bearer();
        $guestPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $guest)
            ->assertCreated()->json('tripToken');
        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor(), pass($guest, $guestPass))->assertOk();

        test()->deleteJson("/v1/trips/{$trip['code']}/me", [], pass($guest, $guestPass))->assertOk();

        test()->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))
            ->assertOk()
            ->assertJsonPath('trip.sharedPlan.setBy', 'Ana');
    });

    it('unshares without deleting anything else', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor(), pass($host, $hostPass))->assertOk();

        test()->deleteJson("/v1/trips/{$trip['code']}/plan", [], pass($host, $hostPass))
            ->assertOk()
            ->assertJsonPath('trip.sharedPlan', null);

        // Still a trip, still everyone in it.
        test()->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))
            ->assertOk()
            ->assertJsonPath('trip.name', 'Lisbon weekend')
            ->assertJsonPath('trip.sharedPlan', null);
    });

    it('is not something a stranger can hang off a trip', function () {
        [, $trip] = hostedTrip();

        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor(), bearer())
            ->assertStatus(401)
            ->assertJsonPath('error.code', 'not_a_member');
    });

    it('refuses a plan that is not one', function () {
        [$host, $trip, $hostPass] = hostedTrip();

        test()->putJson("/v1/trips/{$trip['code']}/plan", ['title' => 'x', 'plan' => ['stops' => []]], pass($host, $hostPass))
            ->assertStatus(422)
            ->assertJsonPath('error.code', 'validation_failed');

        // Coordinates still have to be coordinates, wherever they arrive from.
        test()->putJson("/v1/trips/{$trip['code']}/plan", ['title' => 'x', 'plan' => ['stops' => [
            ['name' => 'Nowhere', 'lat' => 999, 'lng' => 0],
        ]]], pass($host, $hostPass))->assertStatus(422);
    });

    it('goes with the trip', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor(), pass($host, $hostPass))->assertOk();

        test()->deleteJson("/v1/trips/{$trip['code']}", [], pass($host, $hostPass))->assertOk();

        expect(Trip::count())->toBe(0);
    });
});

describe('what a join hands back', function () {
    // iOS decodes `youAreHost` into a plain Bool, so a null here is not a cosmetic difference:
    // it is a trip the member's app cannot read at all. The column default filled the database
    // while the model returned by create() had no such attribute.
    it('says plainly that you are not the host', function () {
        [, $trip] = hostedTrip();

        $joined = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], bearer())
            ->assertCreated();

        expect($joined->json('trip.youAreHost'))->toBe(false)
            ->and($joined->json('trip.youAreHost'))->not->toBeNull();
    });

    it('says plainly that you are not sharing yet', function () {
        // Joining shares nothing; the switch is a separate act, and it has to read as off.
        [, $trip] = hostedTrip();

        $joined = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], bearer())
            ->assertCreated();

        $you = collect($joined->json('trip.members'))->firstWhere('isYou', true);
        expect($you['sharing'])->toBe(false);
    });

    it('still says you are the host when you are', function () {
        [$host, $trip, $hostPass] = hostedTrip();

        test()->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))
            ->assertOk()
            ->assertJsonPath('trip.youAreHost', true);
    });
});

describe('a member\'s own way there', function () {
    function timetabledPlan(): array
    {
        return ['title' => 'Saturday', 'plan' => ['stops' => [
            ['name' => 'Museum', 'lat' => 45.4986, 'lng' => -73.5795, 'arrive' => '10:00', 'depart' => '11:30'],
            ['name' => 'Mount Royal', 'lat' => 45.5048, 'lng' => -73.5878, 'arrive' => '12:00', 'depart' => '14:00'],
            ['name' => 'Old Port', 'lat' => 45.5080, 'lng' => -73.5540, 'arrive' => '14:30', 'depart' => '16:00'],
        ]]];
    }

    function routeAt(array $headers, string $code, string $localTime, array $extra = []): TestResponse
    {
        return test()->postJson("/v1/trips/{$code}/me/route", array_merge([
            'origin' => ['lat' => 45.52, 'lng' => -73.57],
            'mode' => 'walk',
            'localTime' => $localTime,
        ], $extra), $headers);
    }

    it('sends you to the stop the group is at right now', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();

        routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T12:30')
            ->assertOk()
            ->assertJsonPath('stop.index', 1)
            ->assertJsonPath('stop.name', 'Mount Royal');
    });

    it('sends you to the next one when the group has already left', function () {
        // 11:45 is after the museum's departure and before Mount Royal's: you are not chasing
        // a stop nobody is standing at.
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();

        routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T11:45')
            ->assertOk()
            ->assertJsonPath('stop.index', 1);
    });

    it('starts at the beginning when the day has not', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();

        routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T07:00')
            ->assertOk()
            ->assertJsonPath('stop.index', 0)
            ->assertJsonPath('stop.name', 'Museum');
    });

    it('still points at the last stop after the day is over', function () {
        // The group has not evaporated at 18:00, and "you have missed everything" helps nobody
        // find them.
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();

        routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T18:00')
            ->assertOk()
            ->assertJsonPath('stop.index', 2)
            ->assertJsonPath('stop.name', 'Old Port');
    });

    it('goes where you ask when you tap a different stop', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();

        routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T12:30', ['stopIndex' => 0])
            ->assertOk()
            ->assertJsonPath('stop.index', 0)
            ->assertJsonPath('stop.name', 'Museum');
    });

    it('answers with a route of your own, not the plan\'s', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();

        $body = routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T12:30')->assertOk()->json();

        expect($body)->toHaveKeys(['stop', 'minutes', 'distanceMeters', 'encodedPolyline', 'estimated'])
            ->and($body['minutes'])->toBeGreaterThan(0)
            ->and($body['distanceMeters'])->toBeGreaterThan(0);
    });

    it('falls back to the first stop when the plan carries no times', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", ['title' => 'Untimed', 'plan' => ['stops' => [
            ['name' => 'Museum', 'lat' => 45.4986, 'lng' => -73.5795],
            ['name' => 'Mount Royal', 'lat' => 45.5048, 'lng' => -73.5878],
        ]]], pass($host, $hostPass))->assertOk();

        routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T12:30')
            ->assertOk()
            ->assertJsonPath('stop.index', 0);
    });

    it('says so when there is nothing to go to yet', function () {
        [$host, $trip, $hostPass] = hostedTrip();

        routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T12:30')
            ->assertStatus(409)
            ->assertJsonPath('error.code', 'no_shared_plan');
    });

    it('is for members only', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();

        routeAt(bearer(), $trip['code'], '2026-10-08T12:30')
            ->assertStatus(401)
            ->assertJsonPath('error.code', 'not_a_member');
    });

    it('keeps coordinates out of the URL', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();

        $response = routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T12:30')->assertOk();

        expect($response->baseRequest->getRequestUri())->not->toContain('45.52')
            ->and($response->baseRequest->getRequestUri())->not->toContain('-73.57');
    });
});

describe('ending a trip', function () {
    it('tells the people who were in it, rather than letting the map empty', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        $guest = bearer();
        $guestPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $guest)
            ->assertCreated()->json('tripToken');

        test()->deleteJson("/v1/trips/{$trip['code']}", [], pass($host, $hostPass))
            ->assertOk()->assertJsonPath('ended', true);

        test()->getJson("/v1/trips/{$trip['code']}", pass($guest, $guestPass))
            ->assertStatus(410)
            ->assertJsonPath('error.code', 'trip_ended')
            ->assertJsonPath('error.message', 'This trip has ended.');
    });

    it('says nothing to anyone who was not in it', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->deleteJson("/v1/trips/{$trip['code']}", [], pass($host, $hostPass))->assertOk();

        // No pass at all: the same answer as a code that was never real.
        test()->getJson("/v1/trips/{$trip['code']}", bearer())
            ->assertStatus(404)
            ->assertJsonPath('error.code', 'trip_not_found');

        // A pass for a different trip is not evidence about this code either, or holding any
        // pass would become a way to test which codes once existed.
        [, , $otherPass] = hostedTrip('Porto');
        test()->getJson("/v1/trips/{$trip['code']}", pass(bearer(), $otherPass))
            ->assertStatus(404)
            ->assertJsonPath('error.code', 'trip_not_found');
    });

    it('does not turn expiry into an announcement', function () {
        // A trip that simply ran its thirty days is not news, and this is why: the pass was
        // minted to expire with the trip, so by the time the trip is gone the pass is too, and
        // there is nothing left to tell a former member apart from a stranger.
        [, $trip, $hostPass] = hostedTrip();

        test()->travel(31)->days();

        // A fresh session, because thirty-one days outlives that too; the trip pass is the old
        // one, which is the thing under test.
        test()->getJson("/v1/trips/{$trip['code']}", pass(signedIn(), $hostPass))
            ->assertStatus(404)
            ->assertJsonPath('error.code', 'trip_not_found');

        test()->travelBack();
    });

    it('leaves nothing behind to make the telling possible', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], bearer())->assertCreated();

        test()->deleteJson("/v1/trips/{$trip['code']}", [], pass($host, $hostPass))->assertOk();

        // The rows are gone, not flagged: the message is read from the caller's own pass.
        expect(Trip::count())->toBe(0)
            ->and(TripMember::count())->toBe(0);
    });

    it('is still the host\'s alone to do', function () {
        [, $trip] = hostedTrip();
        $guest = bearer();
        $guestPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $guest)
            ->assertCreated()->json('tripToken');

        test()->deleteJson("/v1/trips/{$trip['code']}", [], pass($guest, $guestPass))
            ->assertStatus(403)
            ->assertJsonPath('error.code', 'not_the_host');

        test()->getJson("/v1/trips/{$trip['code']}", pass($guest, $guestPass))->assertOk();
    });
});

describe('rate limits', function () {
    it('counts trip traffic per member, so a group on one wifi is not throttled', function () {
        // The whole point. Everyone here shares an IP, as a group in one hotel does.
        [$host, $trip, $hostPass] = hostedTrip();
        config(['odyssey.rate_limits.trip_member' => 2]);

        $guest = bearer();
        $guestPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $guest)
            ->assertCreated()->json('tripToken');

        $position = ['lat' => 38.71, 'lng' => -9.13, 'accuracyM' => 10];
        $this->putJson("/v1/trips/{$trip['code']}/me/position", $position, pass($host, $hostPass))->assertOk();
        $this->putJson("/v1/trips/{$trip['code']}/me/position", $position, pass($host, $hostPass))->assertOk();
        $this->putJson("/v1/trips/{$trip['code']}/me/position", $position, pass($host, $hostPass))->assertStatus(429);

        // The host has spent their allowance; the person next to them has not.
        $this->putJson("/v1/trips/{$trip['code']}/me/position", $position, pass($guest, $guestPass))->assertOk();
    });

    it('does not count trip traffic against the per-IP global limit', function () {
        // Six phones at one position and one refresh every five seconds exceed `global`, which
        // is why these routes are outside it.
        [$host, $trip, $hostPass] = hostedTrip();
        config(['odyssey.rate_limits.global' => 1]);

        foreach (range(1, 3) as $i) {
            $this->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))->assertOk();
        }
    });

    it('bounds forged passes by address, since there is no member to count them against', function () {
        [, $trip] = hostedTrip();
        config(['odyssey.rate_limits.trip_member' => 2]);

        $headers = pass(bearer(), 'not-a-real-pass');
        $this->getJson("/v1/trips/{$trip['code']}", $headers)->assertStatus(401);
        $this->getJson("/v1/trips/{$trip['code']}", $headers)->assertStatus(401);
        $this->getJson("/v1/trips/{$trip['code']}", $headers)->assertStatus(429);
    });

    it('still holds a ceiling on trip traffic from one address', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        config(['odyssey.rate_limits.trip_ip' => 2, 'odyssey.rate_limits.trip_member' => 500]);

        $guest = bearer();
        $guestPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $guest)
            ->assertCreated()->json('tripToken');

        $this->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))->assertOk();
        $this->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))->assertOk();

        // Under their own member limit, but the address has had its share.
        $this->getJson("/v1/trips/{$trip['code']}", pass($guest, $guestPass))
            ->assertStatus(429)
            ->assertJsonPath('error.code', 'rate_limited');
    });
});

describe('the log', function () {
    it('never says where somebody is when a position cannot be saved', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        // As Postgres does it, the refusal repeats the row.
        DB::unprepared("CREATE TRIGGER refuse BEFORE UPDATE ON trip_members BEGIN SELECT RAISE(ABORT, 'failing row contains 38.712345'); END");
        $lines = [];
        Log::listen(function (MessageLogged $line) use (&$lines) {
            $lines[] = $line->level.' '.$line->message.' '.json_encode(array_map(fn ($value) => $value instanceof Throwable ? (string) $value : $value, $line->context), JSON_UNESCAPED_SLASHES);
        });

        test()->putJson("/v1/trips/{$trip['code']}/me/position", ['lat' => 38.712345, 'lng' => -9.123456], pass($host, $hostPass))->assertStatus(500);

        expect($lines)->toHaveCount(1)
            ->and($lines[0])->toStartWith('error A database query failed.')->toContain('trips/{code}/me/position')->toContain('QueryException')
            ->not->toContain('712345')->not->toContain('123456')->not->toContain($trip['code']);
    });

    it('still says what went wrong otherwise', function () {
        Route::post('/v1/boom', fn () => throw new RuntimeException('a mistake'))->middleware('api');
        $lines = [];
        Log::listen(function (MessageLogged $line) use (&$lines) {
            $lines[] = $line->message;
        });

        test()->postJson('/v1/boom')->assertStatus(500);

        expect($lines)->toBe(['a mistake']);
    });
});
