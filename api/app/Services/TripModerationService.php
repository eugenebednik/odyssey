<?php

namespace App\Services;

use App\Domain\ReportReason;
use App\Exceptions\ApiException;
use App\Models\Trip;
use App\Models\TripBlock;
use App\Models\TripMember;
use App\Models\TripRemoval;
use App\Models\TripReport;
use Illuminate\Support\Collection;
use Illuminate\Support\Facades\DB;
use Illuminate\Validation\ValidationException;

/**
 * Reporting somebody to the organizer of a group trip, blocking them for oneself, and removing them.
 *
 * Anyone with the link gets in under any name, so nobody can be recognised for certain. Whoever was
 * removed is kept out by the account they had, and a guest by an invite that lets nobody in.
 */
class TripModerationService
{
    /** Reporting twice does not count twice: the later reason stands. Null = the day on the trip. */
    public function report(Trip $trip, TripMember $by, ?string $memberId, ReportReason $reason): void
    {
        if ($memberId === null) {
            if ($trip->shared_plan === null) {
                throw new ApiException(409, 'no_shared_plan', 'There is no day on this trip.');
            }
        } else {
            $about = $this->other($trip, $by, $memberId, 'reason', 'You cannot report yourself.');
            if ($about->is_host) {
                throw new ApiException(409, 'organizer_reported', 'The organizer cannot be reported to themselves. Block them, leave the trip, or write to us.');
            }
        }

        TripReport::updateOrCreate(['trip_id' => $trip->id, 'member_id' => $by->id, 'about_member_id' => $memberId], ['reason' => $reason]);
    }

    /** The organizer has looked at it. Null = the day on the trip. */
    public function dismissReports(Trip $trip, ?string $memberId): void
    {
        TripReport::where('trip_id', $trip->id)->where('about_member_id', $memberId)->delete();
    }

    public function block(Trip $trip, TripMember $by, string $memberId): void
    {
        $other = $this->other($trip, $by, $memberId, 'member', 'You cannot block yourself.');
        TripBlock::firstOrCreate(['member_id' => $by->id, 'blocked_member_id' => $other->id], ['trip_id' => $trip->id]);
    }

    public function unblock(TripMember $by, string $memberId): void
    {
        TripBlock::where('member_id', $by->id)->where('blocked_member_id', $memberId)->delete();
    }

    /**
     * Out of the trip at once, and not back in with the same link. The reports about them go with their row.
     * Somebody who has left by themselves meanwhile may still have been removed for a reason, so the invite
     * closes all the same.
     */
    public function remove(Trip $trip, TripMember $organizer, string $memberId): Trip
    {
        return DB::transaction(function () use ($trip, $organizer, $memberId): Trip {
            $trip = Trip::whereKey($trip->id)->lockForUpdate()->first() ?? throw new ApiException(410, 'trip_ended', 'This trip has ended.');
            if ($memberId === $organizer->id) {
                throw ValidationException::withMessages(['member' => 'To leave your own trip, end it for everyone.']);
            }

            $member = $trip->members()->whereKey($memberId)->first();
            if ($member?->user_id !== null) {
                TripRemoval::firstOrCreate(['trip_id' => $trip->id, 'user_id' => $member->user_id]);
            }
            $member?->forgetWhoSetTheDay();
            $member?->delete();

            $trip->invite_open = false;
            $trip->save();

            return $trip->refresh();
        });
    }

    /**
     * Everybody this person does not see on the map, whoever asked for it, and whether it was this person.
     *
     * @return Collection<string, bool> by the id of the other one
     */
    public function blocksOf(TripMember $viewer): Collection
    {
        return TripBlock::where('member_id', $viewer->id)->orWhere('blocked_member_id', $viewer->id)->get()
            ->groupBy(fn (TripBlock $block) => $block->member_id === $viewer->id ? $block->blocked_member_id : $block->member_id)
            ->map(fn (Collection $blocks) => $blocks->contains('member_id', $viewer->id));
    }

    /**
     * The reasons given, each once.
     *
     * @return Collection<string, list<string>> by the id of the person, and '' for the day
     */
    public function reportsIn(Trip $trip): Collection
    {
        return TripReport::where('trip_id', $trip->id)->get()
            ->groupBy(fn (TripReport $report) => (string) $report->about_member_id)
            ->map(fn (Collection $reports) => $reports->map(fn (TripReport $report) => $report->reason->value)->unique()->sort()->values()->all());
    }

    private function other(Trip $trip, TripMember $by, string $memberId, string $field, string $notYourself): TripMember
    {
        if ($memberId === $by->id) {
            throw ValidationException::withMessages([$field => $notYourself]);
        }

        return $trip->members()->whereKey($memberId)->first()
            ?? throw new ApiException(404, 'not_in_trip', 'That person is not in this trip any more.');
    }
}
