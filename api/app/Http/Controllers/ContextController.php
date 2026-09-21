<?php

namespace App\Http\Controllers;

use App\Http\Requests\ContextRequest;
use App\Services\ContextService;
use Illuminate\Http\JsonResponse;

class ContextController extends Controller
{
    public function __invoke(ContextRequest $request, ContextService $context): JsonResponse
    {
        return response()->json($context->describe($request->coordinates('location.'), $request->localTime()));
    }
}
