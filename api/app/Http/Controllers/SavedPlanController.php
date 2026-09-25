<?php

namespace App\Http\Controllers;

use App\Http\Requests\SavePlanRequest;
use App\Models\User;
use App\Services\SavedPlanService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class SavedPlanController extends Controller
{
    public function __construct(private readonly SavedPlanService $plans) {}

    public function store(SavePlanRequest $request): JsonResponse
    {
        $plan = $this->plans->save(
            $this->account($request),
            (string) $request->input('title'),
            (array) $request->input('plan'),
        );

        return response()->json(['plan' => $this->plans->present($plan)], 201);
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
