<?php

namespace App\Services;

use App\Domain\TripCode;
use App\Exceptions\ApiException;
use App\Models\Trip;
use App\Models\TripMember;
use App\Models\User;
use Carbon\CarbonImmutable;
use Illuminate\Support\Facades\DB;

/**
 * Group trips: creating one, joining one by its link, and answering "where is everybody".
 *
 * Two rules run through all of it. A trip is reachable by anyone holding its link, so it has to
 * die on its own — nothing here ever extends `expires_at`. And a member's position is a single
 * pair of columns that gets overwritten, so there is no history to show, leak or subpoena.
 */
class TripService
{
    /** @param array{lifetime_days: int, web_url: string, max_members: int, position_max_age_seconds: int} $config */
    public function __construct(private readonly array $config) {}

    public function create(User $host, string $name): Trip
    {
        $trip = Trip::create([
            'host_user_id' => $host->id,
            'code' => $this->unusedCode(),
            'name' => $name,
            'expires_at' => CarbonImmutable::now()->addDays($this->config['lifetime_days']),
        ]);

        // The host is a member like anyone else — they appear on the map only if they opt in.
        TripMember::create([
            'trip_id' => $trip->id,
            'user_id' => $host->id,
            'display_name' => $host->display_name,
            'is_host' => true,
        ]);

        return $trip->fresh('members');
    }

    /**
     * An expired trip is treated as one that never existed: the link simply stops working, and
     * the rows go at the next prune. Saying "expired" rather than "not found" would confirm to
     * a stranger that the code was real, so both answer the same way.
     */
    public function byCode(string $code): Trip
    {
        $trip = $this->findByCode($code);

        if ($trip === null) {
            throw new ApiException(404, 'trip_not_found', 'That trip link is not valid any more.');
        }

        return $trip;
    }

    /**
     * The live trip for a code, or null. An expired trip counts as gone: it answers exactly like
     * a code that never existed, so a stranger cannot learn that one was ever real.
     */
    public function findByCode(string $code): ?Trip
    {
        $normalised = TripCode::normalise($code);

        $trip = TripCode::looksValid($normalised)
            ? Trip::where('code', $normalised)->first()
            : null;

        return $trip === null || $trip->hasExpired() ? null : $trip;
    }

    /**
     * Joining does not share anything. It puts a name in the list; the position stays null
     * until the person opts in, which is a separate, revocable act.
     */
    public function join(Trip $trip, string $displayName, ?User $user = null): TripMember
    {
        if ($user !== null) {
            $existing = $trip->members()->where('user_id', $user->id)->first();
            if ($existing !== null) {
                return $existing;
            }
        }

        if ($trip->members()->count() >= $this->config['max_members']) {
            throw new ApiException(409, 'trip_full', 'This trip already has as many people as it can hold.');
        }

        return TripMember::create([
            'trip_id' => $trip->id,
            'user_id' => $user?->id,
            'display_name' => $displayName,
            // Spelled out rather than left to the column defaults. A model built by create()
            // keeps only what it was handed, so a default that fills the database still reads
            // back as null here — which is how `youAreHost: null` reached the clients on every
            // join response, and why iOS, whose Trip takes a plain Bool, could not decode a
            // trip it had just joined.
            'is_host' => false,
            'sharing' => false,
        ]);
    }

    public function member(Trip $trip, string $memberId): TripMember
    {
        $member = $trip->members()->whereKey($memberId)->first();

        if ($member === null) {
            throw new ApiException(404, 'not_a_member', 'You are not part of this trip.');
        }

        return $member;
    }

    /** Leaving erases the row, so the person and their last position both go, and their name on the day they added. */
    public function leave(TripMember $member): void
    {
        DB::transaction(function () use ($member): void {
            $member->forgetWhoSetTheDay();
            $member->delete();
        });
    }

    /** The host ending a trip early takes every member and position with it. */
    public function end(Trip $trip): void
    {
        $trip->delete();
    }

    /**
     * Attaches the day plan the group is working from. A trip holds one: a group goes to one
     * place at a time, so a second plan replaces the first rather than queueing behind it.
     *
     * It keeps what a plan sent as a link keeps, the zone its times are in and the time it starts
     * at. A route or a starting point posted with it would say where somebody was, so they stop here.
     *
     * @param  array<string, mixed>  $plan
     */
    public function sharePlan(Trip $trip, TripMember $member, string $title, array $plan): Trip
    {
        $trip->forceFill([
            'shared_plan_title' => $title,
            'shared_plan' => SharedPlanService::clean($plan) + array_filter(
                ['timeZone' => $plan['timeZone'] ?? null, 'startTime' => $plan['startTime'] ?? null], fn (?string $value) => $value !== null,
            ),
            // The name, not the id: it is what "Roman added this" needs. When Roman leaves, the
            // day stays and his name goes (TripMember::forgetWhoSetTheDay).
            'shared_plan_set_by' => $member->display_name,
            'shared_plan_set_at' => CarbonImmutable::now(),
        ])->save();

        return $trip;
    }

    /** Unshares the plan. Nothing else holds it, so this is an erasure rather than a flag. */
    public function unsharePlan(Trip $trip): Trip
    {
        $trip->forceFill([
            'shared_plan_title' => null,
            'shared_plan' => null,
            'shared_plan_set_by' => null,
            'shared_plan_set_at' => null,
        ])->save();

        return $trip;
    }

    /** @return list<Trip> */
    public function hostedBy(User $user): array
    {
        return Trip::where('host_user_id', $user->id)
            ->where('expires_at', '>', CarbonImmutable::now())
            ->orderByDesc('created_at')
            ->get()
            ->all();
    }

    /**
     * The trip as one member should see it.
     *
     * A pin is shown only while it is worth trusting. A phone that stopped pinging has had the
     * app closed or lost signal, and a pin left sitting where someone used to be is worse than
     * no pin — it sends the rest of the group to the wrong pub.
     *
     * @return array<string, mixed>
     */
    public function present(Trip $trip, TripMember $viewer): array
    {
        $stale = CarbonImmutable::now()->subSeconds($this->config['position_max_age_seconds']);

        $members = $trip->members()->orderBy('created_at')->get()->map(function (TripMember $member) use ($viewer, $stale): array {
            $fresh = $member->hasPosition() && $member->position_at !== null && $member->position_at->greaterThan($stale);

            return [
                'id' => $member->id,
                'displayName' => $member->display_name,
                'isHost' => $member->is_host,
                'isYou' => $member->id === $viewer->id,
                'sharing' => $member->sharing,
                // Null covers three different situations on purpose — not opted in, opted out,
                // or gone quiet — because the map draws the same nothing for all three.
                'position' => $fresh ? [
                    'lat' => (float) $member->latitude,
                    'lng' => (float) $member->longitude,
                    'accuracyM' => $member->accuracy_m,
                    'at' => $member->position_at?->utc()->format('Y-m-d\TH:i:s\Z'),
                ] : null,
            ];
        })->all();

        return [
            'code' => $trip->code,
            'name' => $trip->name,
            'shareUrl' => TripCode::shareUrl($this->config['web_url'], $trip->code),
            'expiresAt' => $trip->expires_at->utc()->format('Y-m-d\TH:i:s\Z'),
            'youAreHost' => $viewer->is_host,
            'sharedPlan' => $trip->sharedPlan(),
            'members' => $members,
        ];
    }

    /**
     * Codes are random, so a clash is vanishingly unlikely — but "unlikely" is not "never" when
     * the consequence is two trips sharing a link, so the database decides.
     */
    private function unusedCode(): string
    {
        for ($attempt = 0; $attempt < 5; $attempt++) {
            $code = TripCode::generate();

            if (! Trip::where('code', $code)->exists()) {
                return $code;
            }
        }

        throw new ApiException(503, 'trip_code_unavailable', 'Could not start a trip just now. Try again.');
    }
}
