<?php

namespace App\Http\Controllers;

use App\Http\Requests\CreateSessionRequest;
use App\Services\TokenService;
use Illuminate\Http\JsonResponse;

class SessionController extends Controller
{
    public function store(CreateSessionRequest $request, TokenService $tokens): JsonResponse
    {
        $session = $tokens->issue((string) $request->input('client'));

        return response()->json([
            'token' => $session['token'],
            'tokenType' => 'Bearer',
            'expiresAt' => $session['expiresAt']->utc()->format('Y-m-d\TH:i:s\Z'),
        ], 201);
    }
}
