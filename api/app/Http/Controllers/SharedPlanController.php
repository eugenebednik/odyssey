<?php

namespace App\Http\Controllers;

use App\Http\Requests\CreateSharedPlanRequest;
use App\Services\SharedPlanService;
use Illuminate\Http\JsonResponse;

/** Day plans sent as a link: `/p/{id}`. No account on either side. */
class SharedPlanController extends Controller
{
    public function __construct(private readonly SharedPlanService $plans) {}

    public function store(CreateSharedPlanRequest $request): JsonResponse
    {
        $plan = $this->plans->share((string) $request->input('title'), (array) $request->validated('plan'));

        return response()->json(['sharedPlan' => $this->plans->present($plan, withPlan: false)], 201);
    }

    public function show(string $id): JsonResponse
    {
        return response()->json(['sharedPlan' => $this->plans->present($this->plans->find($id))]);
    }
}
