<?php

namespace App\Services;

use App\Domain\Timetable;
use App\Domain\TripCode;
use App\Exceptions\ApiException;
use App\Models\Trip;
use App\Models\TripMember;
use App\Models\User;
use Carbon\CarbonImmutable;
use Closure;
use Illuminate\Support\Facades\DB;
use Illuminate\Validation\ValidationException;

/**
 * Group trips: creating one, joining one by its link, and answering "where is everybody".
 *
 * Three rules run through all of it. A trip is reachable by anyone holding its link, so it has to
 * die on its own: `expires_at` is 30 days after the last day (after the start, for a trip that has
 * none). It moves only with that day, which can never be more than a year ahead. The moment the last
 * day is over, `ends_at`, everybody goes off the map at once and the positions are erased. And a
 * member's position is a single pair of columns that gets overwritten, so there is no history to show,
 * leak or subpoena.
 */
class TripService
{
    private const string OVER = 'The trip is over. Nobody is on the map any more.';

    /** @param array{lifetime_days: int, max_days_ahead: int, web_url: string, max_members: int, position_max_age_seconds: int} $config */
    public function __construct(private readonly array $config, private readonly TripModerationService $moderation) {}

    /** `$timeZone` comes with every `$lastDay`: a date has no end without a clock. */
    public function create(User $host, string $name, ?string $lastDay = null, ?string $timeZone = null): Trip
    {
        $trip = new Trip([
            'host_user_id' => $host->id,
            'code' => $this->unusedCode(),
            'name' => $name,
            'expires_at' => CarbonImmutable::now()->addDays($this->config['lifetime_days']),
        ]);
        $trip->time_zone = $timeZone;
        if ($lastDay !== null) {
            $this->setLastDay($trip, $lastDay);
        }
        $this->workOutTheEnd($trip);
        $trip->save();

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
        return $this->findByCode($code) ?? throw self::notFound();
    }

    /**
     * The trip behind an invite. Once the trip is over or the organizer has closed the invite, it is dead
     * for whoever is not in it yet, and answers like a code that never was. Somebody whose account is in it still gets in, also on
     * another device: the host may want to make the trip longer there.
     */
    public function byInvite(string $code, ?User $user): Trip
    {
        $trip = $this->byCode($code);

        if (($trip->isOver() || ! $trip->invite_open || $trip->hasRemoved($user))
            && ! ($user !== null && $trip->members()->where('user_id', $user->id)->exists())) {
            throw self::notFound();
        }

        return $trip;
    }

    private static function notFound(): ApiException
    {
        return new ApiException(404, 'trip_not_found', 'That trip link is not valid any more.');
    }

    /**
     * The live trip for a code, or null. An expired trip counts as gone: it answers exactly like
     * a code that never existed, so a stranger cannot learn that one was ever real.
     *
     * Every request for a trip comes through here, so whichever is the first after the trip is over
     * erases the positions, before anything is shown and before the trip can go on again.
     */
    public function findByCode(string $code): ?Trip
    {
        $normalised = TripCode::normalise($code);

        $trip = TripCode::looksValid($normalised)
            ? Trip::where('code', $normalised)->first()
            : null;

        if ($trip === null || $trip->hasExpired()) {
            return null;
        }

        $this->eraseIfOver($trip);

        return $trip;
    }

    private function eraseIfOver(Trip $trip): void
    {
        if ($trip->isOver()) {
            TripMember::takeOffTheMap(Trip::whereKey($trip->id));
        }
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

    /**
     * Whose row a trip pass stands for. A pass names the trip it was minted for, so one cannot be
     * carried to another.
     *
     * @param  array<string, mixed>  $claims  of a pass that TokenService has verified
     */
    public function memberFromPass(Trip $trip, array $claims): TripMember
    {
        if (($claims['tid'] ?? null) !== $trip->id) {
            throw new ApiException(401, 'not_a_member', 'That trip pass is for a different trip.');
        }

        return $this->member($trip, (string) ($claims['sub'] ?? ''));
    }

    /** For whatever begins where somebody stands: once the trip is over, nobody's position is asked for. */
    public function refuseWhenOver(Trip $trip): void
    {
        if ($trip->isOver()) {
            throw new ApiException(409, 'trip_over', self::OVER);
        }
    }

    /** The one position we hold for this member, for as long as the trip is not over. */
    public function putPosition(Trip $trip, TripMember $member, float $latitude, float $longitude, ?int $accuracyMetres): void
    {
        $this->refuseWhenOver($trip);
        $member->putPosition($latitude, $longitude, $accuracyMetres);
    }

    /**
     * What the host can change: the last day, in both directions, also of a trip that is over or that has
     * none, and whether somebody new can join. Null = stays as it is. `$timeZone` is only for a trip that has
     * no clock of its own yet: the host may be in another country than the trip.
     */
    public function changeByHost(Trip $trip, ?string $lastDay, ?string $timeZone, ?bool $inviteOpen): Trip
    {
        return $this->change($trip, function (Trip $trip) use ($lastDay, $timeZone, $inviteOpen): void {
            if ($lastDay !== null) {
                $trip->time_zone ??= $timeZone;
                $this->setLastDay($trip, $lastDay);
            }
            $trip->invite_open = $inviteOpen ?? $trip->invite_open;
        });
    }

    private function setLastDay(Trip $trip, string $lastDay): void
    {
        if ($trip->time_zone === null) {
            throw ValidationException::withMessages(['timeZone' => 'The time zone is needed to know when the last day ends.']);
        }

        // Yesterday is not too early: a night out that began then can still be going on.
        if ($lastDay < CarbonImmutable::now($trip->time_zone)->subDay()->format('Y-m-d')) {
            throw ValidationException::withMessages(['lastDay' => 'The last day cannot be a day that is over.']);
        }

        $this->refuseTooFarAhead($lastDay, $trip->time_zone, 'lastDay');
        $trip->last_day = $lastDay;
    }

    /** A trip dies on its own, so no date anybody sends may keep it alive for ever. */
    private function refuseTooFarAhead(string $day, string $timeZone, string $field): void
    {
        $days = $this->config['max_days_ahead'];

        if ($day > CarbonImmutable::now($timeZone)->addDays($days)->format('Y-m-d')) {
            throw ValidationException::withMessages([$field => "The last day of a trip can be at most $days days ahead."]);
        }
    }

    /**
     * Changes the day or the last day, and works out anew when the trip is over.
     *
     * The trip is read again and held while that happens: a day from one member and a last day from
     * the host can arrive together, and neither may undo the other. The positions go before a trip
     * that is over goes on, so that nobody is put back on the map, and after a change that ends it.
     *
     * @param  Closure(Trip): void  $change
     */
    private function change(Trip $trip, Closure $change): Trip
    {
        return DB::transaction(function () use ($trip, $change): Trip {
            $trip = Trip::whereKey($trip->id)->lockForUpdate()->first() ?? throw new ApiException(410, 'trip_ended', 'This trip has ended.');

            $this->eraseIfOver($trip);
            $change($trip);
            $this->workOutTheEnd($trip);
            $trip->save();
            $this->eraseIfOver($trip);

            return $trip;
        });
    }

    /**
     * One moment for everybody: the end of the last day by the clock at the place, or the end of the
     * last stop when the day shared for that date goes on past midnight. No later than the end of the
     * day after, whatever times somebody sends. Wall clock times, so that a night on which the clocks
     * change ends when the clock there says so.
     */
    private function workOutTheEnd(Trip $trip): void
    {
        if ($trip->last_day === null) {
            return;
        }

        $plan = $trip->shared_plan ?? [];
        $minutes = ($plan['date'] ?? null) === $trip->last_day
            ? min(max(Timetable::DAY, Timetable::end($plan)), 2 * Timetable::DAY)
            : Timetable::DAY;

        // Kept in UTC, as every instant is: the column does not say which zone it is in.
        $trip->ends_at = CarbonImmutable::parse($trip->last_day, $trip->time_zone)
            ->addDays(intdiv($minutes, Timetable::DAY))
            ->setTime(intdiv($minutes % Timetable::DAY, 60), $minutes % 60)
            ->utc();
        $trip->expires_at = $trip->ends_at->addDays($this->config['lifetime_days']);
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
     * The clock of the trip becomes that of the day, and a day after the last one makes the trip longer,
     * never shorter. A day that comes without a zone is read by the clock the trip has, and one without a
     * date changes neither: older apps send no more than the stops.
     *
     * @param  array<string, mixed>  $plan
     */
    public function sharePlan(Trip $trip, TripMember $member, string $title, array $plan): Trip
    {
        return $this->change($trip, function (Trip $trip) use ($member, $title, $plan): void {
            $plan['timeZone'] ??= $trip->time_zone;

            if (isset($plan['date'], $plan['timeZone'])) {
                $trip->time_zone = $plan['timeZone'];

                if ($trip->last_day !== null && $plan['date'] > $trip->last_day) {
                    $this->refuseTooFarAhead($plan['date'], $plan['timeZone'], 'plan.date');
                    $trip->last_day = $plan['date'];
                }
            }

            // Another day: what was wrong with the one before is no news any more.
            $this->moderation->dismissReports($trip, null);
            $trip->forceFill([
                'shared_plan_title' => $title,
                'shared_plan' => SharedPlanService::clean($plan) + array_filter(
                    ['timeZone' => $plan['timeZone'], 'startTime' => $plan['startTime'] ?? null], fn (?string $value) => $value !== null,
                ),
                // The name, not the id: it is what "Roman added this" needs. When Roman leaves, the
                // day stays and his name goes (TripMember::forgetWhoSetTheDay).
                'shared_plan_set_by' => $member->display_name,
                'shared_plan_set_at' => CarbonImmutable::now(),
            ]);
        });
    }

    /**
     * Unshares the plan. Nothing else holds it, so this is an erasure rather than a flag. The clock of
     * the trip stays: its last day still ends where the group is.
     */
    public function unsharePlan(Trip $trip): Trip
    {
        return $this->change($trip, function (Trip $trip): void {
            $this->moderation->dismissReports($trip, null);
            $trip->forceFill([
                'shared_plan_title' => null,
                'shared_plan' => null,
                'shared_plan_set_by' => null,
                'shared_plan_set_at' => null,
            ]);
        });
    }

    /** @return list<Trip> */
    public function hostedBy(User $user): array
    {
        return Trip::where('host_user_id', $user->id)
            ->where('expires_at', '>', CarbonImmutable::now())
            ->orderByDesc('created_at')
            ->get()
            ->each(fn (Trip $trip) => $this->eraseIfOver($trip))
            ->all();
    }

    /**
     * The trip as one member should see it.
     *
     * A pin is shown only while it is worth trusting. A phone that stopped pinging has had the
     * app closed or lost signal, and a pin left sitting where someone used to be is worse than
     * no pin — it sends the rest of the group to the wrong pub.
     *
     * Two people of whom one has blocked the other are not on each other's map. Only the one who did it is
     * told so. What was reported is for the host alone, and by whom is told to nobody.
     *
     * @return array<string, mixed>
     */
    public function present(Trip $trip, TripMember $viewer): array
    {
        $now = CarbonImmutable::now();
        $stale = $now->subSeconds($this->config['position_max_age_seconds']);
        // Asked here too, for a position that was on its way in when the trip ended.
        $over = $trip->isOver();
        $blocks = $this->moderation->blocksOf($viewer);
        $reports = $viewer->is_host ? $this->moderation->reportsIn($trip) : collect();

        $members = $trip->members()->orderBy('created_at')->get()->map(function (TripMember $member) use ($viewer, $stale, $over, $blocks, $reports): array {
            $apart = $blocks->has($member->id);
            $fresh = ! $over && ! $apart && $member->hasPosition() && $member->position_at !== null && $member->position_at->greaterThan($stale);

            return [
                'id' => $member->id,
                'displayName' => $member->display_name,
                'isHost' => $member->is_host,
                'isYou' => $member->id === $viewer->id,
                'sharing' => $member->sharing && ! $over && ! $apart,
                'blocked' => $blocks->get($member->id) === true,
                // Null covers three different situations on purpose — not opted in, opted out,
                // or gone quiet — because the map draws the same nothing for all three.
                'position' => $fresh ? [
                    'lat' => (float) $member->latitude,
                    'lng' => (float) $member->longitude,
                    'accuracyM' => $member->accuracy_m,
                    'at' => $member->position_at?->utc()->format('Y-m-d\TH:i:s\Z'),
                ] : null,
            ] + self::reports($reports->get($member->id));
        })->all();
        $day = $trip->sharedPlan();

        return [
            'code' => $trip->code,
            'name' => $trip->name,
            'shareUrl' => TripCode::shareUrl($this->config['web_url'], $trip->code),
            'lastDay' => $trip->last_day,
            'timeZone' => $trip->time_zone,
            'endsAt' => ($trip->ends_at ?? $trip->expires_at)->utc()->format('Y-m-d\TH:i:s\Z'),
            'over' => $over,
            // A phone's clock may be wrong, so it measures `endsAt` against this.
            'now' => $now->utc()->format('Y-m-d\TH:i:s\Z'),
            'expiresAt' => $trip->expires_at->utc()->format('Y-m-d\TH:i:s\Z'),
            'youAreHost' => $viewer->is_host,
            'inviteOpen' => $trip->invite_open,
            'sharedPlan' => $day === null ? null : $day + self::reports($reports->get('')),
            'members' => $members,
        ];
    }

    /**
     * Absent rather than empty: whoever is not the host is not even told that there could be some.
     *
     * @param  list<string>|null  $reasons
     * @return array{reports?: list<string>}
     */
    private static function reports(?array $reasons): array
    {
        return $reasons === null ? [] : ['reports' => $reasons];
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
