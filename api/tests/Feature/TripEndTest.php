<?php

use App\Contracts\RoutePlanner;
use App\Models\Trip;
use App\Models\TripMember;
use App\Services\TokenService;
use App\Services\TripService;
use Carbon\CarbonImmutable;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Support\Facades\Cache;

uses(RefreshDatabase::class);

/*
 * When a group trip is over: section 16 of design/2026-12-three-steps/spec.md. A trip has a last day, it is
 * over at one moment for everybody, and from then on nobody is on the map and no position is held.
 */

/** Christmas Eve, 10 in the morning in New York. */
beforeEach(fn () => test()->travelTo(CarbonImmutable::parse('2026-12-24 15:00', 'UTC')));

/** @return array{array<string, string>, array<string, mixed>, string} the host's headers, the trip, the host's pass */
function tripUntil(?string $lastDay, ?string $timeZone = 'America/New_York'): array
{
    $host = signedIn();
    $created = test()->postJson('/v1/trips', ['name' => 'New York', 'lastDay' => $lastDay, 'timeZone' => $timeZone], $host)->assertCreated();

    return [$host, $created->json('trip'), $created->json('tripToken')];
}

/** A day with one stop per pair of times. */
function dayOn(?string $date, ?string $timeZone, array $times, ?string $startTime = null): array
{
    return ['title' => 'A day out', 'plan' => ['date' => $date, 'timeZone' => $timeZone, 'startTime' => $startTime, 'stops' => array_map(
        fn (array $stop, int $i) => ['name' => "Stop $i", 'lat' => 40.72, 'lng' => -74.0, 'arrive' => $stop[0], 'depart' => $stop[1]],
        $times, array_keys($times),
    )]];
}

/** At this moment (UTC), with a session that has not run out by then. */
function at(string $utc, string $pass): array
{
    test()->travelTo(CarbonImmutable::parse($utc, 'UTC'));

    return pass(bearer(), $pass);
}

const HERE = ['lat' => 40.72, 'lng' => -74.0, 'accuracyM' => 10];

/** @return list<array<string, mixed>> what is really in the database of where anybody is */
function heldPositions(): array
{
    return TripMember::where('sharing', true)->orWhereNotNull('latitude')->orWhereNotNull('longitude')
        ->orWhereNotNull('accuracy_m')->orWhereNotNull('position_at')->get()->toArray();
}

describe('the last day', function () {
    it('says when the trip is over, and with what clock to measure that', function () {
        [, $trip] = tripUntil('2026-12-28');

        expect($trip)->toMatchArray([
            'lastDay' => '2026-12-28', 'timeZone' => 'America/New_York', 'over' => false,
            'endsAt' => '2026-12-29T05:00:00Z', 'now' => '2026-12-24T15:00:00Z',
            // 30 days after that, and no longer after the start.
            'expiresAt' => '2027-01-28T05:00:00Z',
        ])->and(Trip::sole()->getRawOriginal('last_day'))->toBe('2026-12-28')
            ->and(Trip::sole()->getRawOriginal('ends_at'))->toBe('2026-12-29 05:00:00');
    });

    it('ends at midnight by the clock at the place, on every kind of night', function (string $now, string $zone, string $lastDay, string $endsAt) {
        test()->travelTo(CarbonImmutable::parse($now, 'UTC'));

        expect(tripUntil($lastDay, $zone)[1]['endsAt'])->toBe($endsAt);
    })->with([
        'Tokyo' => ['2026-12-24', 'Asia/Tokyo', '2026-12-28', '2026-12-28T15:00:00Z'],
        'New York' => ['2026-12-24', 'America/New_York', '2026-12-28', '2026-12-29T05:00:00Z'],
        'the day the clocks go back' => ['2026-10-25', 'America/New_York', '2026-11-01', '2026-11-02T05:00:00Z'],
        'the evening before it' => ['2026-10-25', 'America/New_York', '2026-10-31', '2026-11-01T04:00:00Z'],
        'the day the clocks go forward' => ['2027-03-01', 'America/New_York', '2027-03-14', '2027-03-15T04:00:00Z'],
        // In Beirut they go forward at midnight: that Sunday begins at one.
        'a midnight that is not there' => ['2027-03-01', 'Asia/Beirut', '2027-03-27', '2027-03-27T22:00:00Z'],
        'a zone under its older name' => ['2026-12-24', 'Asia/Calcutta', '2026-12-28', '2026-12-28T18:30:00Z'],
    ]);

    it('can be a year ahead and not a day more, whoever sends it', function () {
        tripUntil('2027-12-24');
        test()->postJson('/v1/trips', ['name' => 'x', 'lastDay' => '2027-12-25', 'timeZone' => 'America/New_York'], signedIn())
            ->assertStatus(422)->assertJsonPath('error.details.lastDay.0', 'The last day of a trip can be at most 365 days ahead.');

        [$host, $trip, $pass] = tripUntil('2026-12-28');
        $url = "/v1/trips/{$trip['code']}";
        test()->patchJson($url, ['lastDay' => '2027-12-25'], pass($host, $pass))->assertStatus(422)->assertJsonStructure(['error' => ['details' => ['lastDay']]]);
        test()->putJson("$url/plan", dayOn('2027-12-25', 'America/New_York', [['10:00', '11:00']]), pass($host, $pass))
            ->assertStatus(422)->assertJsonPath('error.code', 'validation_failed');
        test()->getJson($url, pass($host, $pass))->assertOk()->assertJsonPath('trip.lastDay', '2026-12-28')->assertJsonPath('trip.sharedPlan', null);

        test()->patchJson($url, ['lastDay' => '2027-12-24'], pass($host, $pass))->assertOk()->assertJsonPath('trip.endsAt', '2027-12-25T05:00:00Z');
        // Today is what it is at the place: there it is the 25th already.
        test()->postJson('/v1/trips', ['name' => 'x', 'lastDay' => '2027-12-25', 'timeZone' => 'Asia/Tokyo'], signedIn())->assertCreated();
    });

    it('refuses a last day that is none', function (array $body, string $field) {
        test()->postJson('/v1/trips', ['name' => 'x'] + $body, signedIn())->assertStatus(422)->assertJsonStructure(['error' => ['details' => [$field]]]);

        expect(Trip::count())->toBe(0);
    })->with([
        'without a clock' => [['lastDay' => '2026-12-28'], 'timeZone'],
        'a zone that is none' => [['lastDay' => '2026-12-28', 'timeZone' => 'Mars/Olympus'], 'timeZone'],
        'no such day' => [['lastDay' => '2027-02-29', 'timeZone' => 'America/New_York'], 'lastDay'],
        'a moment' => [['lastDay' => '2026-12-28T10:00:00Z', 'timeZone' => 'America/New_York'], 'lastDay'],
        'long over' => [['lastDay' => '2026-12-22', 'timeZone' => 'America/New_York'], 'lastDay'],
    ]);

    it('takes the date of a night out that is still going on', function () {
        // Half past midnight on the 25th, in the bar since the 24th.
        test()->travelTo(CarbonImmutable::parse('2026-12-25 05:30', 'UTC'));
        [$host, $trip, $pass] = tripUntil('2026-12-24');

        test()->putJson("/v1/trips/{$trip['code']}/plan", dayOn('2026-12-24', 'America/New_York', [['23:00', '02:00']]), pass($host, $pass))
            ->assertOk()->assertJsonPath('trip.over', false)->assertJsonPath('trip.endsAt', '2026-12-25T07:00:00Z');
    });
});

describe('a night out on the last day', function () {
    it('ends with its last stop', function (string $lastDay, array $times, ?string $startTime, string $endsAt) {
        test()->travelTo(CarbonImmutable::parse($lastDay.' 15:00', 'UTC'));
        [$host, $trip, $pass] = tripUntil($lastDay);

        test()->putJson("/v1/trips/{$trip['code']}/plan", dayOn($lastDay, 'America/New_York', $times, $startTime), pass($host, $pass))
            ->assertOk()->assertJsonPath('trip.endsAt', $endsAt)->assertJsonPath('trip.lastDay', $lastDay);
    })->with([
        'home by six' => ['2026-12-28', [['16:00', '18:00']], '15:30', '2026-12-29T05:00:00Z'],
        'until a quarter past two' => ['2026-12-28', [['23:00', '00:30'], ['00:45', '02:15']], '22:45', '2026-12-29T07:15:00Z'],
        'sets off at five to midnight' => ['2026-12-28', [['00:05', '01:05'], ['01:15', '02:15']], '23:55', '2026-12-29T07:15:00Z'],
        'the last stop has only a beginning' => ['2026-12-28', [['23:00', '00:30'], ['01:00', null]], null, '2026-12-29T06:00:00Z'],
        // The clocks go back at two: one o'clock comes twice, and three is an hour later than it looks.
        'the clocks go back, before it' => ['2026-10-31', [['23:00', '01:30']], '22:45', '2026-11-01T05:30:00Z'],
        'the clocks go back, after it' => ['2026-10-31', [['23:00', '03:00']], '22:45', '2026-11-01T08:00:00Z'],
        'the clocks go forward' => ['2027-03-13', [['23:00', '03:30']], '22:45', '2027-03-14T07:30:00Z'],
        'until a time that is not there' => ['2027-03-13', [['23:00', '02:30']], '22:45', '2027-03-14T07:30:00Z'],
        // Times that mean nothing keep no trip alive for weeks.
        'going round and round' => ['2026-12-28', array_fill(0, 25, ['10:00', '09:00']), null, '2026-12-30T05:00:00Z'],
    ]);

    it('only counts on that day', function () {
        [$host, $trip, $pass] = tripUntil('2026-12-28');

        test()->putJson("/v1/trips/{$trip['code']}/plan", dayOn('2026-12-27', 'America/New_York', [['23:00', '03:00']]), pass($host, $pass))
            ->assertOk()->assertJsonPath('trip.endsAt', '2026-12-29T05:00:00Z');
    });

    it('is over at midnight again when the day is taken off', function () {
        [$host, $trip, $pass] = tripUntil('2026-12-28');
        test()->putJson("/v1/trips/{$trip['code']}/plan", dayOn('2026-12-28', 'Asia/Tokyo', [['23:00', '03:00']]), pass($host, $pass))
            ->assertOk()->assertJsonPath('trip.endsAt', '2026-12-28T18:00:00Z');

        // The clock stays that of the day: the group is where it was.
        test()->deleteJson("/v1/trips/{$trip['code']}/plan", [], pass($host, $pass))
            ->assertOk()->assertJsonPath('trip.timeZone', 'Asia/Tokyo')->assertJsonPath('trip.endsAt', '2026-12-28T15:00:00Z');
    });
});

describe('the moment it is over', function () {
    it('takes everybody off the map at once, and out of the database', function () {
        [, $trip, $hostPass] = tripUntil('2026-12-24');
        $url = "/v1/trips/{$trip['code']}";
        $guestPass = joinAs('Ana', $trip['code'], bearer());

        // One second before midnight there.
        foreach ([$hostPass, $guestPass] as $pass) {
            test()->putJson("$url/me/position", HERE, at('2026-12-25 04:59:59', $pass))->assertOk();
        }
        test()->getJson($url, pass([], $guestPass))->assertOk()->assertJsonPath('trip.over', false)
            ->assertJsonPath('trip.members.0.position.lat', 40.72)->assertJsonPath('trip.members.1.position.lat', 40.72);
        expect(heldPositions())->toHaveCount(2);

        // Whoever comes first, and whatever they ask.
        $seen = test()->getJson($url, at('2026-12-25 05:00:00', $guestPass))->assertOk()->assertJsonPath('trip.over', true)->json('trip.members');
        expect(array_column($seen, 'position'))->toBe([null, null])
            ->and(array_column($seen, 'sharing'))->toBe([false, false])
            ->and(array_column($seen, 'displayName'))->toBe(['Roman', 'Ana'])
            ->and(heldPositions())->toBe([]);
    });

    it('takes no position after it, and says so in words', function () {
        [, $trip, $pass] = tripUntil('2026-12-24');
        test()->putJson("/v1/trips/{$trip['code']}/me/position", HERE, at('2026-12-25 04:59:00', $pass))->assertOk();

        test()->putJson("/v1/trips/{$trip['code']}/me/position", HERE, at('2026-12-25 05:00:00', $pass))->assertStatus(409)
            ->assertExactJson(['error' => ['code' => 'trip_over', 'message' => 'The trip is over. Nobody is on the map any more.']]);
        expect(heldPositions())->toBe([]);

        // Switching off still works, for a client that had not heard.
        test()->deleteJson("/v1/trips/{$trip['code']}/me/position", [], pass([], $pass))->assertOk()->assertJsonPath('trip.over', true);
    });

    it('sends nobody on their way any more, and pays for no route', function () {
        [$host, $trip, $pass] = tripUntil('2026-12-24');
        $url = "/v1/trips/{$trip['code']}";
        $ask = ['origin' => ['lat' => 40.71, 'lng' => -74.01], 'mode' => 'walk', 'localTime' => '2026-12-25T00:00'];
        test()->mock(RoutePlanner::class)->shouldReceive('leg')->once()->andReturnNull();

        test()->putJson("$url/plan", dayOn('2026-12-24', 'America/New_York', [['20:00', '21:00']]), pass($host, $pass))->assertOk();
        test()->postJson("$url/me/route", $ask, at('2026-12-25 04:59:59', $pass))->assertOk();

        $headers = at('2026-12-25 05:00:00', $pass);
        test()->postJson("$url/me/route", $ask, $headers)->assertStatus(409)
            ->assertExactJson(['error' => ['code' => 'trip_over', 'message' => 'The trip is over. Nobody is on the map any more.']]);
        // Also when there is no day to go to: that it is over is the news.
        test()->deleteJson("$url/plan", [], $headers)->assertOk();
        test()->postJson("$url/me/route", $ask, $headers)->assertStatus(409)->assertJsonPath('error.code', 'trip_over');
    });

    it('is erased by the clean-up when nobody asks for the trip', function () {
        [, $over, $overPass] = tripUntil('2026-12-24');
        [, $running, $runningPass] = tripUntil('2026-12-25');
        test()->putJson("/v1/trips/{$over['code']}/me/position", HERE, at('2026-12-25 04:59:00', $overPass))->assertOk();
        test()->putJson("/v1/trips/{$running['code']}/me/position", HERE, pass([], $runningPass))->assertOk();

        test()->artisan('trips:prune')->assertSuccessful();
        expect(heldPositions())->toHaveCount(2);

        test()->travelTo(CarbonImmutable::parse('2026-12-25 05:00', 'UTC'));
        test()->artisan('trips:prune')->assertSuccessful();
        expect(array_column(heldPositions(), 'trip_id'))->toBe([Trip::where('code', $running['code'])->sole()->id])
            // Both trips are still there, with the people in them.
            ->and(TripMember::count())->toBe(2);
    });

    it('is erased within a minute by anybody\'s request', function () {
        [, $trip, $pass] = tripUntil('2026-12-24');
        test()->putJson("/v1/trips/{$trip['code']}/me/position", HERE, at('2026-12-25 04:59:30', $pass))->assertOk();

        test()->travelTo(CarbonImmutable::parse('2026-12-25 05:00:31', 'UTC'));
        test()->getJson('/healthz')->assertOk();

        expect(heldPositions())->toBe([]);
    });

    it('is seen in the list of the host too', function () {
        [, $trip, $pass] = tripUntil('2026-12-24');
        test()->putJson("/v1/trips/{$trip['code']}/me/position", HERE, at('2026-12-25 04:59:00', $pass))->assertOk();
        test()->travelTo(CarbonImmutable::parse('2026-12-25 05:00', 'UTC'));
        Cache::put('odyssey.trips.pruned-at', true, 60); // the clean-up has just been

        test()->getJson('/v1/trips', signedIn())->assertOk()->assertJsonPath('trips.0.over', true)->assertJsonPath('trips.0.members.0.position', null);
        expect(heldPositions())->toBe([]);
    });

    it('keeps nothing that was on its way in when sharing ended', function () {
        // Two requests at the same time: this one had read the row before the other changed it.
        [, , $pass] = tripUntil('2026-12-24');
        $id = app(TokenService::class)->verify($pass, TokenService::TYPE_TRIP)['sub'];
        TripMember::find($id)->putPosition(40.71, -74.01, 10);

        $late = TripMember::find($id);
        TripMember::find($id)->stopSharing();
        $late->putPosition(40.72, -74.0, 10);
        expect(heldPositions())->toBe([]);

        // And the other way round: a switch-off that had read the row while nobody was sharing.
        $off = TripMember::find($id);
        TripMember::find($id)->putPosition(40.72, -74.0, 10);
        $off->stopSharing();
        expect(heldPositions())->toBe([]);
    });

    it('shows nobody even while a position is still in the database', function () {
        [, , $pass] = tripUntil('2026-12-24');
        $member = TripMember::find(app(TokenService::class)->verify($pass, TokenService::TYPE_TRIP)['sub']);
        test()->travelTo(CarbonImmutable::parse('2026-12-25 04:59:59', 'UTC'));
        $member->putPosition(40.72, -74.0, 10);
        test()->travelTo(CarbonImmutable::parse('2026-12-25 05:00', 'UTC'));

        expect(app(TripService::class)->present(Trip::sole(), $member)['members'][0])->toMatchArray(['sharing' => false, 'position' => null]);
    });

    it('comes at once when a day from further east ends it', function () {
        // Three in the afternoon of the 24th in New York; in Tokyo that day has been over for hours.
        [$host, $trip, $pass] = tripUntil('2026-12-24');
        test()->travelTo(CarbonImmutable::parse('2026-12-24 20:00', 'UTC'));
        test()->putJson("/v1/trips/{$trip['code']}/me/position", HERE, pass($host, $pass))->assertOk();

        test()->putJson("/v1/trips/{$trip['code']}/plan", dayOn('2026-12-24', 'Asia/Tokyo', [['10:00', '11:00']]), pass($host, $pass))
            ->assertOk()->assertJsonPath('trip.over', true);
        expect(heldPositions())->toBe([]);
    });

    it('closes the invite for whoever is not in the trip yet', function () {
        [$host, $trip, $pass] = tripUntil('2026-12-24');
        $ana = signedIn('ana', 'Ana');
        joinAs('Ana', $trip['code'], $ana);
        $url = "/v1/trips/{$trip['code']}";
        test()->travelTo(CarbonImmutable::parse('2026-12-25 05:00', 'UTC'));

        foreach ([bearer(), signedIn('bea', 'Bea')] as $stranger) {
            test()->getJson("$url/open", $stranger)->assertStatus(404)->assertJsonPath('error.code', 'trip_not_found');
            test()->postJson("$url/join", ['displayName' => 'Bea'], $stranger)->assertStatus(404)->assertJsonPath('error.code', 'trip_not_found');
        }

        // On another device, where only their account says who they are.
        foreach ([$host, $ana] as $member) {
            test()->getJson("$url/open", $member)->assertOk();
            test()->postJson("$url/join", ['displayName' => 'x'], $member)->assertCreated()->assertJsonPath('trip.over', true);
        }
        expect(TripMember::count())->toBe(2);

        test()->patchJson($url, ['lastDay' => '2026-12-26'], pass($host, $pass))->assertOk();
        test()->getJson("$url/open", bearer())->assertOk();
    });
});

describe('until then', function () {
    it('goes on between two days', function () {
        [$host, $trip, $pass] = tripUntil('2026-12-28');
        test()->putJson("/v1/trips/{$trip['code']}/plan", dayOn('2026-12-24', 'America/New_York', [['11:00', '12:00']]), pass($host, $pass))->assertOk();

        // The day after the only day there is, and nobody has added the next one.
        $headers = at('2026-12-26 02:00', $pass);
        test()->putJson("/v1/trips/{$trip['code']}/me/position", HERE, $headers)->assertOk()
            ->assertJsonPath('trip.over', false)->assertJsonPath('trip.members.0.position.lat', 40.72);
        test()->artisan('trips:prune')->assertSuccessful();
        expect(heldPositions())->toHaveCount(1);
    });

    it('gets longer with a later day, and never shorter with an earlier one', function () {
        [, $trip, $hostPass] = tripUntil('2026-12-26');
        $guest = pass([], joinAs('Ana', $trip['code'], bearer()));
        $send = fn (?string $date, ?string $zone) => test()->putJson("/v1/trips/{$trip['code']}/plan", dayOn($date, $zone, [['10:00', '11:00']]), $guest)->assertOk()->json('trip');

        expect($send('2026-12-28', 'America/New_York'))->toMatchArray(['lastDay' => '2026-12-28', 'endsAt' => '2026-12-29T05:00:00Z', 'expiresAt' => '2027-01-28T05:00:00Z'])
            ->and($send('2026-12-25', 'America/New_York'))->toMatchArray(['lastDay' => '2026-12-28', 'endsAt' => '2026-12-29T05:00:00Z'])
            // The group has flown on: the same last day, by the clock where they are now.
            ->and($send('2026-12-27', 'Asia/Tokyo'))->toMatchArray(['lastDay' => '2026-12-28', 'timeZone' => 'Asia/Tokyo', 'endsAt' => '2026-12-28T15:00:00Z', 'expiresAt' => '2027-01-27T15:00:00Z'])
            // A clock without a day is not the clock of the trip.
            ->and($send(null, 'Europe/Lisbon'))->toMatchArray(['lastDay' => '2026-12-28', 'timeZone' => 'Asia/Tokyo', 'endsAt' => '2026-12-28T15:00:00Z']);
    });

    it('keeps its clock when a day comes without one', function () {
        [$host, $trip, $pass] = tripUntil('2026-12-28', 'Europe/Lisbon');
        $url = "/v1/trips/{$trip['code']}";
        $send = fn (array $day) => test()->putJson("$url/plan", $day, pass($host, $pass))->assertOk()->json('trip');

        expect($send(dayOn('2026-12-28', null, [['20:00', '01:00']])))
            ->toMatchArray(['lastDay' => '2026-12-28', 'timeZone' => 'Europe/Lisbon', 'endsAt' => '2026-12-29T01:00:00Z'])
            // The day is read by that clock too: in the answer, by me/route, and for a later last day.
            ->and($send(dayOn('2026-12-30', null, [['10:00', '11:00'], ['12:00', '13:00']])))
            ->toMatchArray(['lastDay' => '2026-12-30', 'timeZone' => 'Europe/Lisbon', 'endsAt' => '2026-12-31T00:00:00Z'])
            // As the apps from before send it: the stops and nothing else.
            ->and($last = $send(['title' => 'x', 'plan' => ['stops' => dayOn(null, null, [['10:00', '11:00'], ['12:00', '13:00']])['plan']['stops']]]))
            ->toMatchArray(['lastDay' => '2026-12-30', 'timeZone' => 'Europe/Lisbon', 'endsAt' => '2026-12-31T00:00:00Z'])
            ->and($last['sharedPlan']['plan']['timeZone'])->toBe('Europe/Lisbon');

        // Half past ten in Lisbon, on a phone that is still on the time in Tokyo.
        test()->postJson("$url/me/route", ['origin' => ['lat' => 38.7, 'lng' => -9.1], 'mode' => 'walk', 'localTime' => '2026-12-30T19:30'], at('2026-12-30 10:30', $pass))
            ->assertOk()->assertJsonPath('stop.name', 'Stop 0');
    });

    it('holds nobody\'s position longer than it is shown', function () {
        [, $trip, $pass] = tripUntil('2027-08-10');
        $url = "/v1/trips/{$trip['code']}";
        test()->putJson("$url/me/position", HERE, pass([], $pass))->assertOk();
        $held = fn () => TripMember::sole()->only('latitude', 'longitude', 'accuracy_m', 'position_at');

        // Odyssey is closed right after it. The last second somebody is shown that position:
        $headers = at('2026-12-24 15:04:59', $pass);
        test()->artisan('trips:prune')->assertSuccessful();
        test()->getJson($url, $headers)->assertOk()->assertJsonPath('trip.members.0.position.lat', 40.72);

        test()->travelTo(CarbonImmutable::parse('2026-12-24 15:05', 'UTC'));
        $before = test()->getJson($url, $headers)->assertOk()->assertJsonPath('trip.members.0.position', null)->json();
        test()->artisan('trips:prune')->assertSuccessful();

        // Gone, months before the trip is over, and no answer says anything else than before.
        expect(array_filter($held()))->toBe([])
            ->and(test()->getJson($url, $headers)->assertOk()->json())->toBe($before)
            ->and($before['trip']['members'][0]['sharing'])->toBeTrue();

        // Back again: the switch was on all the time, and the next position counts.
        test()->putJson("$url/me/position", HERE, $headers)->assertOk()->assertJsonPath('trip.members.0.position.lat', 40.72);
    });

    it('does not lose a longer trip to a change that was read before it', function () {
        // The guest's request had read the trip when the host's went through.
        [$host, $trip, $pass] = tripUntil('2026-12-26');
        $guestPass = joinAs('Ana', $trip['code'], bearer());
        $raced = false;
        TripMember::retrieved(function (TripMember $member) use (&$raced) {
            if (! $raced && $member->display_name === 'Ana') {
                $raced = true;
                Trip::query()->update(['last_day' => '2026-12-31', 'ends_at' => '2027-01-01 05:00:00']);
            }
        });

        test()->putJson("/v1/trips/{$trip['code']}/plan", dayOn('2026-12-28', 'America/New_York', [['10:00', '11:00']]), pass([], $guestPass))
            ->assertOk()->assertJsonPath('trip.lastDay', '2026-12-31')->assertJsonPath('trip.endsAt', '2027-01-01T05:00:00Z');
    });
});

describe('the host changes the last day', function () {
    it('puts nobody back on the map when the trip goes on after it was over', function (string $by) {
        [, $trip, $hostPass] = tripUntil('2026-12-24');
        $url = "/v1/trips/{$trip['code']}";
        $guestPass = joinAs('Ana', $trip['code'], bearer());
        foreach ([$hostPass, $guestPass] as $pass) {
            test()->putJson("$url/me/position", HERE, at('2026-12-25 04:59:30', $pass))->assertOk();
        }

        // The very first request after the end, half a minute later: the positions would still be fresh.
        $headers = at('2026-12-25 05:00:05', $hostPass);
        $answer = $by === 'the last day'
            ? test()->patchJson($url, ['lastDay' => '2026-12-26'], $headers)
            : test()->putJson("$url/plan", dayOn('2026-12-26', 'America/New_York', [['10:00', '11:00']]), $headers);

        $answer->assertOk()->assertJsonPath('trip.over', false)->assertJsonPath('trip.lastDay', '2026-12-26');
        expect(array_column($answer->json('trip.members'), 'position'))->toBe([null, null])
            ->and(array_column($answer->json('trip.members'), 'sharing'))->toBe([false, false])
            ->and(heldPositions())->toBe([]);

        // Whoever turns it on again is on it again, and only they.
        test()->putJson("$url/me/position", HERE, pass([], $guestPass))->assertOk()
            ->assertJsonPath('trip.members.0.position', null)->assertJsonPath('trip.members.1.position.lat', 40.72);
    })->with(['the last day', 'a later day']);

    it('can end it tonight', function () {
        [$host, $trip, $pass] = tripUntil('2027-01-10');
        $url = "/v1/trips/{$trip['code']}";

        test()->patchJson($url, ['lastDay' => '2026-12-24'], pass($host, $pass))->assertOk()
            ->assertJsonPath('trip.over', false)->assertJsonPath('trip.endsAt', '2026-12-25T05:00:00Z')->assertJsonPath('trip.expiresAt', '2027-01-24T05:00:00Z');

        test()->getJson($url, at('2026-12-25 05:00', $pass))->assertOk()->assertJsonPath('trip.over', true);
    });

    it('is the host\'s alone to do', function () {
        [, $trip] = tripUntil('2026-12-28');
        $guest = pass([], joinAs('Ana', $trip['code'], bearer()));

        test()->patchJson("/v1/trips/{$trip['code']}", ['lastDay' => '2026-12-30'], $guest)->assertStatus(403)->assertJsonPath('error.code', 'not_the_host');
        test()->patchJson("/v1/trips/{$trip['code']}", ['lastDay' => '2026-12-30'], signedIn())->assertStatus(401)->assertJsonPath('error.code', 'not_a_member');

        expect(Trip::sole()->last_day)->toBe('2026-12-28');
    });

    it('keeps the clock of the trip, wherever the host is', function () {
        [$host, $trip, $pass] = tripUntil('2026-12-28', 'Asia/Tokyo');

        test()->patchJson("/v1/trips/{$trip['code']}", ['lastDay' => '2026-12-30', 'timeZone' => 'America/New_York'], pass($host, $pass))
            ->assertOk()->assertJsonPath('trip.timeZone', 'Asia/Tokyo')->assertJsonPath('trip.endsAt', '2026-12-30T15:00:00Z');
    });

    it('needs a date', function (array $body) {
        [$host, $trip, $pass] = tripUntil('2026-12-28');

        test()->patchJson("/v1/trips/{$trip['code']}", $body, pass($host, $pass))->assertStatus(422)->assertJsonPath('error.code', 'validation_failed');
    })->with(['nothing' => [[]], 'null' => [['lastDay' => null]], 'a word' => [['lastDay' => 'tomorrow']], 'long over' => [['lastDay' => '2026-12-22']]]);
});

it('puts nobody back on the map when the trip ends while the host is making it longer', function () {
    [, $trip, $pass] = tripUntil('2026-12-24');
    $headers = at('2026-12-25 04:59:59', $pass);
    test()->putJson("/v1/trips/{$trip['code']}/me/position", HERE, $headers)->assertOk();
    // The end comes after the request has read the trip and before it changes it.
    TripMember::retrieved(fn () => test()->travelTo(CarbonImmutable::parse('2026-12-25 05:00:01', 'UTC')));

    test()->patchJson("/v1/trips/{$trip['code']}", ['lastDay' => '2026-12-26'], $headers)->assertOk()
        ->assertJsonPath('trip.over', false)->assertJsonPath('trip.members.0.position', null);
    expect(heldPositions())->toBe([]);
});

describe('deleting the trip', function () {
    it('happens 30 days after the last day and not before', function () {
        [, $trip, $pass] = tripUntil('2027-02-10');

        // Two months after it was started, and the last second of the 30 days.
        $headers = at('2027-03-13 04:59:59', $pass);
        test()->artisan('trips:prune')->assertSuccessful();
        test()->getJson("/v1/trips/{$trip['code']}", $headers)->assertOk()->assertJsonPath('trip.over', true);

        $headers = at('2027-03-13 05:00:01', $pass);
        test()->getJson("/v1/trips/{$trip['code']}", $headers)->assertStatus(404)->assertJsonPath('error.code', 'trip_not_found');
        test()->artisan('trips:prune')->assertSuccessful();
        expect(Trip::count())->toBe(0)->and(TripMember::count())->toBe(0);
    });
});

describe('the pass', function () {
    it('is renewed for each member when the trip lives longer, and works after the old one has run out', function () {
        [$host, $trip, $hostPass] = tripUntil('2026-12-28');
        $url = "/v1/trips/{$trip['code']}";
        $guestPass = joinAs('Ana', $trip['code'], bearer());
        // Nothing has moved: no new pass.
        test()->getJson($url, pass([], $guestPass))->assertOk()->assertJsonMissingPath('tripToken');

        $newHostPass = test()->patchJson($url, ['lastDay' => '2027-03-01'], pass($host, $hostPass))->assertOk()->json('tripToken');
        $newGuestPass = test()->getJson($url, pass([], $guestPass))->assertOk()->json('tripToken');

        $claims = fn (string $pass) => app(TokenService::class)->verify($pass, TokenService::TYPE_TRIP);
        expect($claims($newHostPass)['sub'])->toBe($claims($hostPass)['sub'])
            ->and($claims($newGuestPass)['sub'])->toBe($claims($guestPass)['sub'])
            ->and($claims($newGuestPass)['exp'])->toBe(Trip::sole()->expires_at->getTimestamp());
        test()->getJson($url, pass([], $newGuestPass))->assertOk()->assertJsonMissingPath('tripToken');

        // The old ones would have ended on 28 January.
        test()->getJson($url, at('2027-02-10', $guestPass))->assertStatus(401)->assertJsonPath('error.code', 'not_a_member');
        test()->putJson("$url/me/position", HERE, pass([], $newGuestPass))->assertOk()->assertJsonPath('trip.members.1.isYou', true);
        test()->patchJson($url, ['lastDay' => '2027-02-20'], pass([], $newHostPass))->assertOk();
        expect(TripMember::count())->toBe(2);
    });

    it('comes with every answer that has the trip in it', function (string $method, string $path, array $body) {
        [, $trip, $pass] = tripUntil('2026-12-28');
        Trip::query()->update(['last_day' => '2027-01-05', 'ends_at' => '2027-01-06 05:00:00', 'expires_at' => '2027-02-05 05:00:00']);

        $new = test()->json($method, "/v1/trips/{$trip['code']}$path", $body, pass([], $pass))->assertOk()->json('tripToken');

        expect(app(TokenService::class)->verify($new, TokenService::TYPE_TRIP)['exp'])->toBe(CarbonImmutable::parse('2027-02-05 05:00', 'UTC')->getTimestamp());
    })->with([
        'the trip' => ['GET', '', []],
        'a position' => ['PUT', '/me/position', HERE],
        'no position' => ['DELETE', '/me/position', []],
        'a day' => ['PUT', '/plan', dayOn('2026-12-27', 'America/New_York', [['10:00', '11:00']])],
        'no day' => ['DELETE', '/plan', []],
    ]);

    it('says that the trip has ended when it outlives a trip that was made shorter', function () {
        [$host, $trip, $hostPass] = tripUntil('2027-03-01');
        $url = "/v1/trips/{$trip['code']}";
        $guestPass = joinAs('Ana', $trip['code'], bearer());
        $newHostPass = test()->patchJson($url, ['lastDay' => '2026-12-24'], pass($host, $hostPass))->assertOk()->json('tripToken');

        // Ana's device was away the whole time. It says so, and not that the host ended it.
        test()->getJson($url, at('2027-01-24 05:00:01', $guestPass))->assertStatus(410)
            ->assertExactJson(['error' => ['code' => 'trip_ended', 'message' => 'This trip has ended.']]);
        test()->getJson($url, pass([], $newHostPass))->assertStatus(404)->assertJsonPath('error.code', 'trip_not_found');
    });
});

describe('a trip without a last day', function () {
    it('is as it was: over and deleted 30 days after its start', function () {
        [$host, $trip, $pass] = hostedTrip();
        $url = "/v1/trips/{$trip['code']}";
        expect($trip)->toMatchArray(['lastDay' => null, 'timeZone' => null, 'over' => false, 'endsAt' => '2027-01-23T15:00:00Z', 'expiresAt' => '2027-01-23T15:00:00Z']);

        // A day gives it a clock and no end, however far away it is.
        test()->putJson("$url/plan", dayOn('2028-06-01', 'America/New_York', [['10:00', '11:00']]), pass($host, $pass))->assertOk()
            ->assertJsonPath('trip.lastDay', null)->assertJsonPath('trip.timeZone', 'America/New_York')->assertJsonPath('trip.expiresAt', '2027-01-23T15:00:00Z')
            ->assertJsonMissingPath('tripToken');

        test()->putJson("$url/me/position", HERE, at('2027-01-23 14:59', $pass))->assertOk()->assertJsonPath('trip.members.0.sharing', true);
        test()->artisan('trips:prune')->assertSuccessful();
        expect(heldPositions())->toHaveCount(1);

        test()->putJson("$url/me/position", HERE, at('2027-01-23 15:00:01', $pass))->assertStatus(404)->assertJsonPath('error.code', 'trip_not_found');
        test()->artisan('trips:prune')->assertSuccessful();
        expect(Trip::count())->toBe(0);
    });

    it('gets one from the host, who then has to say by which clock', function () {
        [$host, $trip, $pass] = hostedTrip();
        $url = "/v1/trips/{$trip['code']}";

        test()->patchJson($url, ['lastDay' => '2026-12-26'], pass($host, $pass))->assertStatus(422)->assertJsonStructure(['error' => ['details' => ['timeZone']]]);
        test()->patchJson($url, ['lastDay' => '2026-12-26', 'timeZone' => 'Europe/Lisbon'], pass($host, $pass))->assertOk()
            ->assertJsonPath('trip.endsAt', '2026-12-27T00:00:00Z')->assertJsonPath('trip.expiresAt', '2027-01-26T00:00:00Z');
    });
});
