<?php

use App\Contracts\RoutePlanner;
use App\Domain\Coordinates;
use App\Integrations\Mock\EstimatedTravel;
use App\Integrations\Mock\MockIdentity;
use App\Models\SavedPlan;
use App\Models\Trip;
use App\Models\TripMember;
use App\Models\User;
use App\Services\AccountService;
use App\Services\TokenService;
use Carbon\CarbonImmutable;
use Illuminate\Cache\Events\KeyWritten;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Log\Events\MessageLogged;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Event;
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

describe('asking whether an invite is still alive', function () {
    it('says yes, and nothing else', function () {
        [, $trip] = hostedTrip('Roman and Ana in Lisbon');

        $response = test()->getJson("/v1/trips/{$trip['code']}/open", bearer())->assertOk();

        // Exactly this: no name of the trip, of the host or of anyone in it.
        expect($response->json())->toBe(['open' => true]);
        // The code as people retype it, as everywhere else.
        test()->getJson('/v1/trips/'.strtolower(implode('-', str_split($trip['code'], 4))).'/open', bearer())->assertOk();
    });

    it('answers the same for a trip that ended, one that ran out and one that never was', function () {
        [$host, $ended, $hostPass] = hostedTrip();
        test()->deleteJson("/v1/trips/{$ended['code']}", [], pass($host, $hostPass))->assertOk();
        [, $expired] = hostedTrip();
        Trip::where('code', $expired['code'])->update(['expires_at' => now()->subMinute()]);

        $answers = array_map(
            fn (string $code) => test()->getJson("/v1/trips/$code/open", bearer())->assertStatus(404)->json('error'),
            [$ended['code'], $expired['code'], 'ZZZZZZZZ'],
        );

        expect($answers[0]['code'])->toBe('trip_not_found')
            ->and($answers[1])->toBe($answers[0])->and($answers[2])->toBe($answers[0]);
    });

    it('needs a session, and no trip pass', function () {
        [, $trip] = hostedTrip();

        test()->getJson("/v1/trips/{$trip['code']}/open")->assertStatus(401);
        test()->getJson("/v1/trips/{$trip['code']}/open", bearer())->assertOk();
        expect(TripMember::count())->toBe(1); // asking is not joining
    });

    it('cannot be used to try codes', function () {
        [, $trip] = hostedTrip();
        config(['odyssey.rate_limits.trip_member' => 2]);
        $headers = bearer();

        $this->getJson('/v1/trips/ZZZZZZZZ/open', $headers)->assertStatus(404);
        $this->getJson('/v1/trips/YYYYYYYY/open', $headers)->assertStatus(404);
        $this->getJson("/v1/trips/{$trip['code']}/open", $headers)->assertStatus(429);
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

    it('takes their name off a day they added when they only leave the trip', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        $guest = bearer();
        $guestPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $guest)->assertCreated()->json('tripToken');
        Trip::where('code', $trip['code'])->first()->forceFill(['shared_plan' => ['stops' => []], 'shared_plan_title' => 'Saturday', 'shared_plan_set_by' => 'Ana', 'shared_plan_set_at' => now()])->save();

        test()->deleteJson("/v1/trips/{$trip['code']}/me", [], pass($guest, $guestPass))->assertOk();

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

    // Joined with a name only, and signed in later: the row is nobody's, and only the pass says whose it is.
    it('takes them out of a trip they joined before signing in, when the pass comes along', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        $guest = bearer();
        $anaPass = joinAs('Ana', $trip['code'], $guest);
        test()->putJson("/v1/trips/{$trip['code']}/me/position", ['lat' => 38.71, 'lng' => -9.13], pass($guest, $anaPass))->assertOk();
        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor(), pass($guest, $anaPass))->assertOk()->assertJsonPath('trip.sharedPlan.setBy', 'Ana');

        // Twice the same one changes nothing.
        test()->deleteJson('/v1/me', ['tripTokens' => [$anaPass, $anaPass]], signedIn('ana', 'Ana'))->assertOk()->assertExactJson(['deleted' => true, 'signInEnded' => false]);

        $seen = test()->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))->assertOk();
        expect(array_column($seen->json('trip.members'), 'displayName'))->toBe(['Roman'])
            ->and($seen->json('trip.sharedPlan.setBy'))->toBe('someone who left')
            ->and(TripMember::whereNotNull('latitude')->count())->toBe(0);
    });

    it('leaves that row alone when no pass comes along, as for the apps that send none', function () {
        [, $trip] = hostedTrip();
        joinAs('Ana', $trip['code'], bearer());

        test()->call('DELETE', '/v1/me', server: $this->transformHeadersToServerVars(signedIn('ana', 'Ana')))->assertOk();

        expect(TripMember::where('display_name', 'Ana')->exists())->toBeTrue()
            ->and(User::where('display_name', 'Ana')->exists())->toBeFalse();
    });

    it('ignores a pass to the row of somebody else\'s account', function () {
        [, $trip, $hostPass] = hostedTrip();
        $eugenePass = joinAs('Eugene', $trip['code'], signedIn('eugene', 'Eugene'));

        test()->deleteJson('/v1/me', ['tripTokens' => [$hostPass, $eugenePass]], signedIn('ana', 'Ana'))->assertOk();

        expect(TripMember::orderBy('created_at')->pluck('display_name')->all())->toEqualCanonicalizing(['Roman', 'Eugene'])
            ->and(User::pluck('display_name')->all())->toEqualCanonicalizing(['Roman', 'Eugene']);
    });

    it('is not stopped by a pass that is no good, and still takes the good one', function () {
        [$host, $ended, $endedHostPass] = hostedTrip('Porto');
        $endedPass = joinAs('Ana', $ended['code'], bearer());
        test()->deleteJson("/v1/trips/{$ended['code']}", [], pass($host, $endedHostPass))->assertOk();

        [, $trip] = hostedTrip();
        $good = joinAs('Ana', $trip['code'], bearer());
        joinAs('Bea', $trip['code'], bearer());
        $bea = TripMember::where('display_name', 'Bea')->sole();
        $tokens = app(TokenService::class);
        $inAnHour = CarbonImmutable::now()->addHour();
        $refused = [
            'not a token',
            '',
            null,
            ['a list'],
            7,
            $endedPass,
            // Signed by us, and still not a pass to Bea's row: run out, for another trip, of the other type.
            $tokens->issueTripToken($bea->id, $bea->trip_id, $trip['code'], CarbonImmutable::now()->subMinute()),
            $tokens->issueTripToken($bea->id, 'another-trip', $trip['code'], $inAnHour),
            $tokens->issue('web')['token'],
            substr($tokens->issueTripToken($bea->id, $bea->trip_id, $trip['code'], $inAnHour), 0, -3).'abc',
            $tokens->issueTripToken('00000000-0000-0000-0000-000000000000', $bea->trip_id, $trip['code'], $inAnHour),
        ];

        test()->deleteJson('/v1/me', ['tripTokens' => [...$refused, $good]], signedIn('ana', 'Ana'))->assertOk();

        expect(User::where('display_name', 'Ana')->exists())->toBeFalse()
            ->and(TripMember::pluck('display_name')->all())->toEqualCanonicalizing(['Roman', 'Bea']);
    });

    it('deletes everything or nothing', function () {
        [, $trip] = hostedTrip();
        $guest = bearer();
        $anaPass = joinAs('Ana', $trip['code'], $guest);
        test()->putJson("/v1/trips/{$trip['code']}/plan", planBodyFor(), pass($guest, $anaPass))->assertOk();
        $ana = signedIn('ana', 'Ana');
        User::deleting(fn () => throw new PDOException('the database went away'));

        test()->deleteJson('/v1/me', ['tripTokens' => [$anaPass]], $ana)->assertStatus(500)->assertJsonPath('error.code', 'server_error');

        expect(User::where('display_name', 'Ana')->exists())->toBeTrue()
            ->and(TripMember::where('display_name', 'Ana')->exists())->toBeTrue()
            ->and(Trip::sole()->shared_plan_set_by)->toBe('Ana');
    });

    it('takes up to fifty passes, which fit into one request', function () {
        [, $trip] = hostedTrip();
        $ana = signedIn('ana', 'Ana');
        $passes = array_map(fn () => joinAs('Ana', $trip['code'], bearer()), range(1, 5));
        $fifty = array_merge(...array_fill(0, 10, $passes));

        test()->deleteJson('/v1/me', ['tripTokens' => [...$fifty, $passes[0]]], $ana)->assertStatus(422)->assertJsonPath('error.code', 'validation_failed');
        expect(User::where('display_name', 'Ana')->exists())->toBeTrue();

        test()->deleteJson('/v1/me', ['tripTokens' => $fifty], $ana)->assertOk();
        expect(TripMember::where('display_name', 'Ana')->exists())->toBeFalse();
    });

    it('does not take a body it cannot read for no body', function () {
        test()->call('DELETE', '/v1/me', server: $this->transformHeadersToServerVars(['Content-Type' => 'application/json'] + signedIn()), content: '{"tripTokens": [')
            ->assertStatus(400)->assertJsonPath('error.code', 'bad_request');

        expect(User::count())->toBe(1);
    });

    // Also the answer to a second DELETE after the answer to the first got lost.
    it('refuses a token whose account has since been deleted', function () {
        $host = signedIn();
        test()->deleteJson('/v1/me', [], $host)->assertOk();

        foreach (['GET', 'DELETE'] as $method) {
            test()->json($method, '/v1/me', [], $host)
                ->assertStatus(401)
                ->assertJsonPath('error.code', 'sign_in_required');
        }
    });

    it('says that a sign-in has run out in another way, because then the account is still there', function () {
        $host = signedIn();
        test()->travel(31)->days();

        test()->deleteJson('/v1/me', [], $host)->assertStatus(401)->assertJsonPath('error.code', 'token_expired');
        expect(User::count())->toBe(1);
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

    it('keeps the day, the zone and the timetable, and nothing else that was sent', function () {
        // The whole answer of POST /v1/plans, posted by a client that does not think about it: it
        // says where the day starts, and draws the way from there.
        [$host, $trip, $hostPass] = hostedTrip();
        $stop = ['name' => 'Museum', 'kind' => 'Museum', 'lat' => 38.7118, 'lng' => -9.13, 'arrive' => '10:00', 'depart' => '11:30'];

        $kept = test()->putJson("/v1/trips/{$trip['code']}/plan", ['title' => 'Saturday', 'plan' => [
            'date' => '2026-10-10', 'timeZone' => 'Europe/Lisbon', 'mode' => 'walk',
            'origin' => ['lat' => 38.7001, 'lng' => -9.1401], 'encodedPolyline' => 'k~kkFjdaw@', 'headline' => 'A loop',
            'stops' => [$stop + ['note' => 'x', 'travelMinutes' => 12, 'address' => 'Rua 1']],
        ]], pass($host, $hostPass))->assertOk()->json('trip.sharedPlan.plan');

        expect($kept)->toEqual(['stops' => [$stop], 'date' => '2026-10-10', 'mode' => 'walk', 'timeZone' => 'Europe/Lisbon'])
            ->and(Trip::first()->shared_plan)->toEqual($kept);
    });

    it('refuses a zone or a day that is none', function (array $plan, int $status) {
        [$host, $trip, $hostPass] = hostedTrip();
        $body = planBodyFor();
        $body['plan'] += $plan;

        test()->putJson("/v1/trips/{$trip['code']}/plan", $body, pass($host, $hostPass))->assertStatus($status);
    })->with([
        'a zone' => [['timeZone' => 'America/Toronto'], 200],
        'a zone under its older name' => [['timeZone' => 'Asia/Calcutta'], 200],
        'none given' => [['timeZone' => null, 'date' => null], 200],
        'no such zone' => [['timeZone' => 'Mars/Olympus'], 422],
        'an offset' => [['timeZone' => '+02:00'], 422],
        'not text' => [['timeZone' => ['Europe/Lisbon']], 422],
        'no such day' => [['date' => '2026-02-30'], 422],
    ]);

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

    // The plan as POST /v1/plans answers for an evening out: the times go past midnight.
    it('follows an evening that goes on past midnight', function (string $localTime, string $stop) {
        $bar = fn (string $id, float $lat, string $open, string $close) => ['id' => $id, 'name' => $id, 'kind' => 'Pub', 'lat' => $lat, 'lng' => -9.13,
            'hours' => ['status' => 'open', 'alwaysOpen' => false, 'today' => [['open' => $open, 'close' => $close]]]];
        $plan = test()->postJson('/v1/plans', [
            'origin' => ['lat' => 38.7118, 'lng' => -9.13], 'localTime' => '2026-10-08T23:00', 'mode' => 'walk',
            'stops' => [$bar('First bar', 38.712, '18:00', '02:00'), $bar('Second bar', 38.713, '18:00', '02:00'), $bar('Last bar', 38.714, '18:00', '02:00')],
        ], bearer())->assertOk()->json();
        expect(array_column($plan['stops'], 'depart'))->toBe(['23:41', '00:23', '01:05']);

        [$host, $trip, $hostPass] = hostedTrip();
        $stops = array_map(fn (array $s) => [...$s['location'], 'name' => $s['name'], 'arrive' => $s['arrive'], 'depart' => $s['depart']], $plan['stops']);
        test()->putJson("/v1/trips/{$trip['code']}/plan", ['title' => 'Bars', 'plan' => ['stops' => $stops]], pass($host, $hostPass))->assertOk();

        routeAt(pass($host, $hostPass), $trip['code'], $localTime)->assertOk()->assertJsonPath('stop.name', $stop);
    })->with([
        'that afternoon' => ['2026-10-08T16:00', 'First bar'],
        'in the first' => ['2026-10-08T23:10', 'First bar'],
        'in the second, before midnight' => ['2026-10-08T23:50', 'Second bar'],
        'in the second, after midnight' => ['2026-10-09T00:20', 'Second bar'],
        'in the last' => ['2026-10-09T00:40', 'Last bar'],
        'just after it all ended' => ['2026-10-09T01:30', 'Last bar'],
    ]);

    describe('by the clock at the place of the plan', function () {
        // The museum until 11:30, Mount Royal until 14:00, the Old Port until 16:00, Montréal time.
        $stopAt = function (string $utc, array $plan, string $deviceClock): string {
            test()->travelTo(CarbonImmutable::parse($utc, 'UTC'));
            [$host, $trip, $hostPass] = hostedTrip();
            $body = timetabledPlan();
            $body['plan'] += $plan;
            test()->putJson("/v1/trips/{$trip['code']}/plan", $body, pass($host, $hostPass))->assertOk();

            return routeAt(pass($host, $hostPass), $trip['code'], $deviceClock)->assertOk()->json('stop.name');
        };

        it('does not care what the phone says', function (string $utc, string $stop) use ($stopAt) {
            $plan = ['date' => '2026-10-10', 'timeZone' => 'America/Toronto'];

            // One phone is set right, one is still on Lisbon time, and one is on the wrong day.
            foreach (['2026-10-10T12:30', '2026-10-10T17:30', '2026-10-13T03:00'] as $deviceClock) {
                expect($stopAt($utc, $plan, $deviceClock))->toBe($stop);
            }
        })->with([
            'before it starts, 07:00 there' => ['2026-10-10 11:00', 'Museum'],
            'in the museum, 11:29 there' => ['2026-10-10 15:29', 'Museum'],
            'after it, 11:30 there' => ['2026-10-10 15:30', 'Mount Royal'],
            'at the last one, 15:00 there' => ['2026-10-10 19:00', 'Old Port'],
            'it is over, 18:00 there' => ['2026-10-10 22:00', 'Old Port'],
            // The day matters too: at 12:30 the day before, nobody is on Mount Royal yet.
            'the day before, 12:30 there' => ['2026-10-09 16:30', 'Museum'],
            'the day after, 09:00 there' => ['2026-10-11 13:00', 'Old Port'],
            // Already the 10th in London, still the 9th there.
            'the evening before, 22:00 there' => ['2026-10-10 02:00', 'Museum'],
        ]);

        it('follows the summer time of the place', function () use ($stopAt) {
            // Clocks there go back on 1 November 2026: 16:15 UTC is 12:15 the day before and 11:15 that day.
            expect($stopAt('2026-10-31 16:15', ['date' => '2026-10-31', 'timeZone' => 'America/Toronto'], '2026-10-31T12:15'))->toBe('Mount Royal')
                ->and($stopAt('2026-11-01 16:15', ['date' => '2026-11-01', 'timeZone' => 'America/Toronto'], '2026-11-01T12:15'))->toBe('Museum');
        });

        it('knows the time without knowing the day', function () use ($stopAt) {
            expect($stopAt('2026-10-10 16:30', ['timeZone' => 'America/Toronto'], '2026-10-10T17:30'))->toBe('Mount Royal');
        });

        it('goes by the phone for a plan that names no zone', function (array $plan, string $deviceClock, string $stop) use ($stopAt) {
            expect($stopAt('2026-10-10 02:00', $plan, $deviceClock))->toBe($stop);
        })->with([
            'no day either' => [[], '2026-10-10T12:30', 'Mount Royal'],
            'on the day' => [['date' => '2026-10-10'], '2026-10-10T12:30', 'Mount Royal'],
            'the day before' => [['date' => '2026-10-10'], '2026-10-09T12:30', 'Museum'],
            'the day after' => [['date' => '2026-10-10'], '2026-10-11T09:00', 'Old Port'],
        ]);

        it('follows an evening past midnight on the day it belongs to', function (string $utc, string $stop) {
            test()->travelTo(CarbonImmutable::parse($utc, 'UTC'));
            [$host, $trip, $hostPass] = hostedTrip();
            test()->putJson("/v1/trips/{$trip['code']}/plan", ['title' => 'Bars', 'plan' => [
                'date' => '2026-10-10', 'timeZone' => 'America/Toronto', 'stops' => [
                    ['name' => 'First bar', 'lat' => 45.5, 'lng' => -73.57, 'arrive' => '23:01', 'depart' => '23:41'],
                    ['name' => 'Last bar', 'lat' => 45.51, 'lng' => -73.57, 'arrive' => '23:50', 'depart' => '00:30'],
                ],
            ]], pass($host, $hostPass))->assertOk();

            routeAt(pass($host, $hostPass), $trip['code'], '2026-10-10T12:00')->assertOk()->assertJsonPath('stop.name', $stop);
        })->with([
            'half past midnight before it' => ['2026-10-10 04:30', 'First bar'],
            'in the first' => ['2026-10-11 03:10', 'First bar'],
            'in the last, after midnight' => ['2026-10-11 04:20', 'Last bar'],
            'afterwards' => ['2026-10-11 05:30', 'Last bar'],
            'the next afternoon' => ['2026-10-11 20:00', 'Last bar'],
        ]);
    });

    it('waits for the first stop of a day that sets off shortly before midnight', function (string $utc, string $stop) {
        test()->travelTo(CarbonImmutable::parse($utc, 'UTC'));
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", ['title' => 'Bars', 'plan' => [
            'date' => '2026-12-23', 'timeZone' => 'America/New_York', 'startTime' => '23:55', 'stops' => [
                ['name' => 'First bar', 'lat' => 40.72, 'lng' => -74.0, 'arrive' => '00:10', 'depart' => '00:50'],
                ['name' => 'Last bar', 'lat' => 40.73, 'lng' => -74.0, 'arrive' => '01:00', 'depart' => '01:40'],
            ],
        ]], pass($host, $hostPass))->assertOk()->assertJsonPath('trip.sharedPlan.plan.startTime', '23:55');

        routeAt(pass($host, $hostPass), $trip['code'], '2026-12-23T12:00')->assertOk()->assertJsonPath('stop.name', $stop);
    })->with([
        'at 10 PM' => ['2026-12-24 03:00', 'First bar'],
        'when it sets off' => ['2026-12-24 04:55', 'First bar'],
        'on the way there, after midnight' => ['2026-12-24 05:05', 'First bar'],
        'in the first' => ['2026-12-24 05:30', 'First bar'],
        'in the last' => ['2026-12-24 06:10', 'Last bar'],
        'the next morning' => ['2026-12-24 15:00', 'Last bar'],
    ]);

    it('keeps no trail of where somebody asked from', function () {
        // A line of the real provider begins where the person stands. A kept answer is a kept position.
        $this->app->instance(RoutePlanner::class, new class extends EstimatedTravel
        {
            public function leg(Coordinates $from, Coordinates $to, string $mode): ?array
            {
                return ['encodedPolyline' => 'a line from there'] + parent::leg($from, $to, $mode);
            }
        });
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();
        Event::fake([KeyWritten::class]);

        foreach ([45.52, 45.519, 45.518] as $lat) {
            routeAt(pass($host, $hostPass), $trip['code'], '2026-10-08T12:30', ['origin' => ['lat' => $lat, 'lng' => -73.57]])
                ->assertOk()->assertJsonPath('encodedPolyline', 'a line from there');
        }

        // The rate limiter counts in the cache too: numbers, and nothing else.
        Event::assertNotDispatched(KeyWritten::class, fn (KeyWritten $event) => ! is_int($event->value));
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

    it('gives out few ways to the group, since each one is paid for', function () {
        [$host, $trip, $hostPass] = hostedTrip();
        test()->putJson("/v1/trips/{$trip['code']}/plan", timetabledPlan(), pass($host, $hostPass))->assertOk();
        $guest = bearer();
        $guestPass = test()->postJson("/v1/trips/{$trip['code']}/join", ['displayName' => 'Ana'], $guest)
            ->assertCreated()->json('tripToken');
        expect(config('odyssey.rate_limits.trip_route_member'))->toBe(30)->and(config('odyssey.rate_limits.trip_route_ip'))->toBe(120);
        config(['odyssey.rate_limits.trip_route_member' => 2, 'odyssey.rate_limits.trip_route_ip' => 3]);

        $way = fn (array $headers) => routeAt($headers, $trip['code'], '2026-10-08T12:30');
        $way(pass($host, $hostPass))->assertOk();
        $way(pass($host, $hostPass))->assertOk();
        $way(pass($host, $hostPass))->assertStatus(429);
        // The others can still ask, until this address has had its share.
        $way(pass($guest, $guestPass))->assertOk();
        $way(pass($guest, $guestPass))->assertStatus(429);

        // The map and the positions go on.
        $this->getJson("/v1/trips/{$trip['code']}", pass($host, $hostPass))->assertOk();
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
