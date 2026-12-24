<?php

namespace App\Http\Controllers;

use App\Http\Requests\VenueSearchRequest;
use App\Services\VenueSearchService;
use Illuminate\Http\JsonResponse;
use Illuminate\Support\Str;

class VenueSearchController extends Controller
{
    public function __invoke(VenueSearchRequest $request, VenueSearchService $search): JsonResponse
    {
        return response()->json($search->search(
            center: $request->coordinates('location.'),
            traveller: $request->origin(),
            label: $request->label(),
            at: $request->localTime(),
            radius: $request->radius(),
            query: Str::squish((string) $request->input('query')),
            limit: (int) $request->input('limit', config('odyssey.search.default_limit')),
            timeFormat: (string) $request->input('timeFormat', '24h'),
        ));
    }
}
