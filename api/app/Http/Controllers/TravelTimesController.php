<?php

namespace App\Http\Controllers;

use App\Http\Requests\TravelTimesRequest;
use App\Services\TravelTimeService;
use Illuminate\Http\JsonResponse;

class TravelTimesController extends Controller
{
    public function __invoke(TravelTimesRequest $request, TravelTimeService $travel): JsonResponse
    {
        return response()->json($travel->times(
            $request->coordinates('origin.'),
            (string) $request->input('mode'),
            $request->destinations(),
        ));
    }
}
