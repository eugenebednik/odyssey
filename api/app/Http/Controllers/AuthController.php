<?php

namespace App\Http\Controllers;

use App\Http\Requests\SignInRequest;
use App\Models\User;
use App\Services\AccountService;
use App\Services\TokenService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

/**
 * Signing in, and signing off for good.
 *
 * Signing in is optional everywhere except hosting a trip and keeping a plan. The rest of
 * Odyssey works without an account and stores nothing.
 */
class AuthController extends Controller
{
    public function store(SignInRequest $request, AccountService $accounts, TokenService $tokens): JsonResponse
    {
        $user = $accounts->signIn(
            (string) $request->input('provider'),
            (string) $request->input('idToken'),
            $request->input('name'),
        );

        $session = $tokens->issue('web', $user->id);

        return response()->json([
            'token' => $session['token'],
            'tokenType' => 'Bearer',
            'expiresAt' => $session['expiresAt']->utc()->format('Y-m-d\TH:i:s\Z'),
            'account' => $user->toProfile(),
        ], 201);
    }

    public function show(Request $request): JsonResponse
    {
        return response()->json(['account' => $this->account($request)->toProfile()]);
    }

    /**
     * Erasure. The account goes and the database takes the hosted trips, every member row in
     * them and the saved plans with it — there is nothing left to ask us for afterwards.
     */
    public function destroy(Request $request, AccountService $accounts): JsonResponse
    {
        $accounts->delete($this->account($request));

        return response()->json(['deleted' => true]);
    }

    private function account(Request $request): User
    {
        /** @var User $user set by the RequireAccount middleware */
        $user = $request->attributes->get('account');

        return $user;
    }
}
