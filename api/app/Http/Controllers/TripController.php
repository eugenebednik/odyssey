<?php

namespace App\Http\Controllers;

use App\Exceptions\ApiException;
use App\Http\Controllers\Concerns\AnswersMembers;
use App\Http\Requests\ChangeTripRequest;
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
    use AnswersMembers;

    public function __construct(private readonly TripService $trips, private readonly TokenService $tokens) {}

    /** Hosting needs an account; joining one does not. */
    public function store(CreateTripRequest $request): JsonResponse
    {
        $host = $this->account($request);
        $trip = $this->trips->create($host, (string) $request->input('name'), $request->input('lastDay'), $request->input('timeZone'));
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

    public function show(Request $request): JsonResponse
    {
        return $this->answer($request, $this->trip($request));
    }

    /** The host's alone: until when everybody can be on the map, and whether somebody new can join. */
    public function update(ChangeTripRequest $request): JsonResponse
    {
        if (! $this->member($request)->is_host) {
            throw new ApiException(403, 'not_the_host', 'Only the person who started this trip can change it.');
        }

        return $this->answer($request, $this->trips->changeByHost(
            $this->trip($request), $request->input('lastDay'), $request->input('timeZone'), $request->has('inviteOpen') ? $request->boolean('inviteOpen') : null,
        ));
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
        return $this->answer($request, $this->trips->sharePlan(
            $this->trip($request),
            $this->member($request),
            (string) $request->input('title'),
            (array) $request->input('plan'),
        ));
    }

    public function unsharePlan(Request $request): JsonResponse
    {
        return $this->answer($request, $this->trips->unsharePlan($this->trip($request)));
    }

    public function destroy(Request $request): JsonResponse
    {
        if (! $this->member($request)->is_host) {
            throw new ApiException(403, 'not_the_host', 'Only the person who started this trip can end it.');
        }

        $this->trips->end($this->trip($request));

        return response()->json(['ended' => true]);
    }

    private function account(Request $request): User
    {
        /** @var User $user set by the RequireAccount middleware */
        $user = $request->attributes->get('account');

        return $user;
    }
}
