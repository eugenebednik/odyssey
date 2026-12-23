<?php

namespace App\Http\Controllers;

use App\Exceptions\ApiException;
use App\Http\Requests\CreateTripRequest;
use App\Http\Requests\SharePlanRequest;
use App\Models\Trip;
use App\Models\TripMember;
use App\Models\User;
use App\Services\TokenService;
use App\Services\TripService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class TripController extends Controller
{
    public function __construct(private readonly TripService $trips, private readonly TokenService $tokens) {}

    /** Hosting needs an account; joining one does not. */
    public function store(CreateTripRequest $request): JsonResponse
    {
        $host = $this->account($request);
        $trip = $this->trips->create($host, (string) $request->input('name'));
        $member = $trip->members()->where('user_id', $host->id)->firstOrFail();

        return response()->json([
            'trip' => $this->trips->present($trip, $member),
            'tripToken' => $this->tokens->issueTripToken($member->id, $trip->id, $trip->code, $trip->expires_at),
        ], 201);
    }

    /** @return JsonResponse the trips this account is hosting that have not expired */
    public function index(Request $request): JsonResponse
    {
        $host = $this->account($request);

        $trips = array_map(
            fn (Trip $trip) => $this->trips->present($trip, $trip->members()->where('user_id', $host->id)->first() ?? new TripMember),
            $this->trips->hostedBy($host),
        );

        return response()->json(['trips' => $trips]);
    }

    /**
     * Is this invite still alive? Asked before anyone is asked for a name. It says that and
     * nothing more: who is in the trip and what it is called is for those who joined.
     */
    public function open(string $code): JsonResponse
    {
        $this->trips->byCode($code);

        return response()->json(['open' => true]);
    }

    public function show(Request $request): JsonResponse
    {
        return response()->json(['trip' => $this->trips->present($this->trip($request), $this->member($request))]);
    }

    /**
     * Attach the day plan the group is working from.
     *
     * Any member may do this, not only the host: the trip is already a trust boundary — anyone
     * with the link is in it — and a plan only the host can change is a plan nobody else can
     * fix. Who set it is recorded, so a surprise change has a name on it.
     */
    public function sharePlan(SharePlanRequest $request): JsonResponse
    {
        $trip = $this->trips->sharePlan(
            $this->trip($request),
            $this->member($request),
            (string) $request->input('title'),
            (array) $request->input('plan'),
        );

        return response()->json(['trip' => $this->trips->present($trip, $this->member($request))]);
    }

    public function unsharePlan(Request $request): JsonResponse
    {
        $trip = $this->trips->unsharePlan($this->trip($request));

        return response()->json(['trip' => $this->trips->present($trip, $this->member($request))]);
    }

    public function destroy(Request $request): JsonResponse
    {
        if (! $this->member($request)->is_host) {
            throw new ApiException(403, 'not_the_host', 'Only the person who started this trip can end it.');
        }

        $this->trips->end($this->trip($request));

        return response()->json(['ended' => true]);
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

    private function account(Request $request): User
    {
        /** @var User $user set by the RequireAccount middleware */
        $user = $request->attributes->get('account');

        return $user;
    }
}
