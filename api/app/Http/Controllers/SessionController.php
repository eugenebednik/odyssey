<?php

namespace App\Http\Controllers;

use App\Http\Requests\CreateSessionRequest;
use App\Services\AccountService;
use App\Services\TokenService;
use Illuminate\Http\JsonResponse;

class SessionController extends Controller
{
    public function store(CreateSessionRequest $request, TokenService $tokens, AccountService $accounts): JsonResponse
    {
        $session = $tokens->issue((string) $request->input('client'));

        return response()->json([
            'token' => $session['token'],
            'tokenType' => 'Bearer',
            'expiresAt' => $session['expiresAt']->utc()->format('Y-m-d\TH:i:s\Z'),
            // Which sign-in providers actually work right now. Clients ask at startup anyway,
            // so this costs nothing and stops them offering a button that can only fail —
            // Sign in with Apple needs a paid Apple developer enrolment, and a deployment
            // without one should simply not show it.
            'signInProviders' => $accounts->availableProviders(),
        ], 201);
    }
}
