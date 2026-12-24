<?php

namespace App\Http\Controllers;

use App\Exceptions\ApiException;
use App\Models\User;
use App\Services\SavedPlanService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class SavedPlanController extends Controller
{
    public function __construct(private readonly SavedPlanService $plans) {}

    /** A day is kept on the phone or in the browser now, or sent as a link. */
    public function store(): never
    {
        throw new ApiException(410, 'saving_ended', 'Days are no longer kept in your account. Send yours as a link instead.');
    }

    public function index(Request $request): JsonResponse
    {
        return response()->json(['plans' => $this->plans->listFor($this->account($request))]);
    }

    public function destroy(Request $request, string $plan): JsonResponse
    {
        $this->plans->delete($this->account($request), $plan);

        return response()->json(['deleted' => true]);
    }

    private function account(Request $request): User
    {
        /** @var User $user set by the RequireAccount middleware */
        $user = $request->attributes->get('account');

        return $user;
    }
}
