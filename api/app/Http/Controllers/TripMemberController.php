<?php

namespace App\Http\Controllers;

use App\Domain\Coordinates;
use App\Http\Controllers\Concerns\AnswersMembers;
use App\Http\Requests\JoinTripRequest;
use App\Http\Requests\MemberRouteRequest;
use App\Http\Requests\TripPositionRequest;
use App\Models\Trip;
use App\Models\User;
use App\Services\AccountService;
use App\Services\TokenService;
use App\Services\TripRouteService;
use App\Services\TripService;
use Carbon\CarbonImmutable;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class TripMemberController extends Controller
{
    use AnswersMembers;

    public function __construct(
        private readonly TripService $trips,
        private readonly TokenService $tokens,
        private readonly AccountService $accounts,
        private readonly TripRouteService $routes,
    ) {}

    /**
     * Your own way to where the group is going.
     *
     * The trip's plan is a loop from whoever made it. Handing that geometry to somebody standing
     * across town would draw them a path they are not on, from a place they are not at.
     */
    public function route(MemberRouteRequest $request): JsonResponse
    {
        /** @var Trip $trip */
        $trip = $request->attributes->get('trip');
        $this->trips->refuseWhenOver($trip);

        $index = $request->input('stopIndex');

        return response()->json($this->routes->toNextStop(
            $trip,
            new Coordinates((float) $request->input('origin.lat'), (float) $request->input('origin.lng')),
            (string) $request->input('mode'),
            CarbonImmutable::parse((string) $request->input('localTime')),
            $index === null ? null : (int) $index,
        ));
    }

    /**
     * Is this invite still alive? Asked before anyone is asked for a name. It says that and
     * nothing more: who is in the trip and what it is called is for those who joined.
     */
    public function open(Request $request, string $code): JsonResponse
    {
        $this->trips->byInvite($code, $this->signedInUser($request));

        return response()->json(['open' => true]);
    }

    /**
     * Open the link, give a name, and you are in the list. No account needed, and nothing is
     * shared yet — joining and sharing your position are deliberately two separate acts.
     */
    public function join(JoinTripRequest $request, string $code): JsonResponse
    {
        $user = $this->signedInUser($request);
        $trip = $this->trips->byInvite($code, $user);
        $member = $this->trips->join($trip, (string) $request->input('displayName'), $user);

        return response()->json([
            'trip' => $this->trips->present($trip, $member),
            'tripToken' => $this->tokens->issueTripToken($member->id, $trip->id, $trip->code, $trip->expires_at),
        ], 201);
    }

    /** Overwrites the one position we hold for this member. There is no second row. */
    public function position(TripPositionRequest $request): JsonResponse
    {
        $this->trips->putPosition(
            $this->trip($request),
            $this->member($request),
            (float) $request->input('lat'),
            (float) $request->input('lng'),
            $request->input('accuracyM') === null ? null : (int) $request->input('accuracyM'),
        );

        return $this->answer($request, $this->trip($request));
    }

    /**
     * Withdrawing consent, which the GDPR says must be as easy as giving it. One call, and the
     * coordinates are gone rather than merely hidden — the member stays in the list by name.
     */
    public function stopSharing(Request $request): JsonResponse
    {
        $this->member($request)->stopSharing();

        return $this->answer($request, $this->trip($request));
    }

    /** Leaving removes the person from the trip entirely, last position included. */
    public function leave(Request $request): JsonResponse
    {
        $this->trips->leave($this->member($request));

        return response()->json(['left' => true]);
    }

    /**
     * A joiner may or may not be signed in. If they are, the membership is tied to the account
     * so that opening the same link on their laptop finds them again instead of adding a pin.
     */
    private function signedInUser(Request $request): ?User
    {
        $claims = (array) $request->attributes->get('session', []);
        $userId = $claims['uid'] ?? null;

        return is_string($userId) && $userId !== '' ? $this->accounts->find($userId) : null;
    }
}
