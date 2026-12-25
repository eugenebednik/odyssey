<?php

namespace App\Http\Controllers;

use App\Exceptions\ApiException;
use App\Http\Controllers\Concerns\AnswersMembers;
use App\Http\Requests\ReportRequest;
use App\Services\TokenService;
use App\Services\TripModerationService;
use App\Services\TripService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

/** Reporting and blocking in a group trip, and what only its organizer can do about it. */
class TripModerationController extends Controller
{
    use AnswersMembers;

    public function __construct(
        private readonly TripModerationService $moderation,
        private readonly TripService $trips,
        private readonly TokenService $tokens,
    ) {}

    public function reportMember(ReportRequest $request, string $code, string $member): JsonResponse
    {
        $this->moderation->report($this->trip($request), $this->member($request), $member, $request->reason());

        return $this->answer($request, $this->trip($request));
    }

    public function reportDay(ReportRequest $request): JsonResponse
    {
        $this->moderation->report($this->trip($request), $this->member($request), null, $request->reason());

        return $this->answer($request, $this->trip($request));
    }

    public function dismissMember(Request $request, string $code, string $member): JsonResponse
    {
        $this->refuseUnlessOrganizer($request);
        $this->moderation->dismissReports($this->trip($request), $member);

        return $this->answer($request, $this->trip($request));
    }

    public function dismissDay(Request $request): JsonResponse
    {
        $this->refuseUnlessOrganizer($request);
        $this->moderation->dismissReports($this->trip($request), null);

        return $this->answer($request, $this->trip($request));
    }

    public function block(Request $request, string $code, string $member): JsonResponse
    {
        $this->moderation->block($this->trip($request), $this->member($request), $member);

        return $this->answer($request, $this->trip($request));
    }

    public function unblock(Request $request, string $code, string $member): JsonResponse
    {
        $this->moderation->unblock($this->member($request), $member);

        return $this->answer($request, $this->trip($request));
    }

    public function remove(Request $request, string $code, string $member): JsonResponse
    {
        $this->refuseUnlessOrganizer($request);

        return $this->answer($request, $this->moderation->remove($this->trip($request), $this->member($request), $member));
    }

    private function refuseUnlessOrganizer(Request $request): void
    {
        if (! $this->member($request)->is_host) {
            throw new ApiException(403, 'not_the_host', 'Only the person who started this trip can do this.');
        }
    }
}
