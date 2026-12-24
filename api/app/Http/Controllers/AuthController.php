<?php

namespace App\Http\Controllers;

use App\Exceptions\ApiException;
use App\Http\Requests\DeleteAccountRequest;
use App\Http\Requests\SignInRequest;
use App\Models\TripMember;
use App\Models\User;
use App\Services\AccountService;
use App\Services\TokenService;
use App\Services\TripService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Throwable;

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
     * them and the saved plans with it — there is nothing left to ask us for afterwards. The passes
     * sent along take the person out of the trips they joined before they signed in.
     */
    public function destroy(DeleteAccountRequest $request, AccountService $accounts, TokenService $tokens, TripService $trips): JsonResponse
    {
        $accounts->delete($this->account($request), $this->membersBehind((array) $request->input('tripTokens'), $tokens, $trips));

        return response()->json(['deleted' => true]);
    }

    /**
     * A pass that is no good, or whose trip is gone, is passed over: it must not keep anybody from
     * deleting their account. Anything else that goes wrong still stops the deletion.
     *
     * @param  array<mixed>  $passes  as they came: whatever is no pass does not verify
     * @return list<TripMember>
     */
    private function membersBehind(array $passes, TokenService $tokens, TripService $trips): array
    {
        $members = [];

        foreach ($passes as $pass) {
            try {
                $claims = $tokens->verify($pass, TokenService::TYPE_TRIP);
            } catch (Throwable) {
                continue;
            }

            try {
                $members[] = $trips->memberFromPass($trips->byCode((string) ($claims['cod'] ?? '')), $claims);
            } catch (ApiException) {
                continue;
            }
        }

        return $members;
    }

    private function account(Request $request): User
    {
        /** @var User $user set by the RequireAccount middleware */
        $user = $request->attributes->get('account');

        return $user;
    }
}
