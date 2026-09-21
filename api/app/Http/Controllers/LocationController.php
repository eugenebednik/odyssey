<?php

namespace App\Http\Controllers;

use App\Exceptions\ApiException;
use App\Http\Requests\LocationSearchRequest;
use App\Http\Requests\ReverseLocationRequest;
use App\Services\LocationService;
use Illuminate\Http\JsonResponse;

class LocationController extends Controller
{
    public function __construct(private readonly LocationService $locations) {}

    public function search(LocationSearchRequest $request): JsonResponse
    {
        $results = $this->locations->search((string) $request->input('query'));

        if ($results === []) {
            throw new ApiException(404, 'location_not_found', 'No place matches that description.');
        }

        return response()->json(['results' => $results]);
    }

    public function reverse(ReverseLocationRequest $request): JsonResponse
    {
        return response()->json(['location' => $this->locations->reverse($request->coordinates())]);
    }
}
