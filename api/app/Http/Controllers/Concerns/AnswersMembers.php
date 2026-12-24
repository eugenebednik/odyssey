<?php

namespace App\Http\Controllers\Concerns;

use App\Models\Trip;
use App\Models\TripMember;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

/** For the controllers behind ResolveTripMember, which need `$trips` (TripService) and `$tokens` (TokenService). */
trait AnswersMembers
{
    /**
     * The trip as this member should see it.
     *
     * Their pass ends when the trip is deleted. When that day has moved since, they get a new one along
     * with the answer, so that a longer trip does not lock anybody out of it, and a shorter one leaves no
     * pass behind that outlives it.
     */
    private function answer(Request $request, Trip $trip): JsonResponse
    {
        $member = $this->member($request);
        $answer = ['trip' => $this->trips->present($trip, $member)];

        if ($request->attributes->get('passEndsAt') !== $trip->expires_at->getTimestamp()) {
            $answer['tripToken'] = $this->tokens->issueTripToken($member->id, $trip->id, $trip->code, $trip->expires_at);
        }

        return response()->json($answer);
    }

    private function trip(Request $request): Trip
    {
        /** @var Trip $trip set by the ResolveTripMember middleware */
        $trip = $request->attributes->get('trip');

        return $trip;
    }

    private function member(Request $request): TripMember
    {
        /** @var TripMember $member set by the ResolveTripMember middleware */
        $member = $request->attributes->get('member');

        return $member;
    }
}
