<?php

namespace App\Services;

use App\Contracts\IdentityVerifier;
use App\Contracts\SignInRevoker;
use App\Exceptions\ApiException;
use App\Models\TripMember;
use App\Models\User;
use Illuminate\Support\Facades\DB;

/**
 * Turns an identity token from Apple or Google into an Odyssey account.
 *
 * Accounts are keyed on (provider, subject) rather than on email, because Apple may hand us a
 * relay address, a different address later, or none at all. The same person signing in with
 * both Apple and Google is therefore two accounts — the honest outcome, since we have no
 * reliable way to know they are the same human and guessing would merge strangers.
 */
class AccountService
{
    /** @param array<string, IdentityVerifier> $verifiers keyed by provider */
    public function __construct(private readonly array $verifiers, private readonly ?SignInRevoker $apple = null) {}

    /** @return list<string> */
    public function availableProviders(): array
    {
        return array_keys($this->verifiers);
    }

    public function signIn(string $provider, string $idToken, ?string $fallbackName = null): User
    {
        $verifier = $this->verifiers[$provider] ?? throw new ApiException(
            503, 'sign_in_unavailable', 'Signing in with '.$provider.' is not available.'
        );

        $identity = $verifier->verify($idToken)->withFallbackName($fallbackName);

        $user = User::firstOrNew([
            'provider' => $identity->provider,
            'provider_subject' => $identity->subject,
        ]);

        // A name the person has already set is theirs to keep; we only fill in a blank. The
        // email is refreshed because a relay address can be turned off and reissued.
        $user->display_name = $user->exists && trim((string) $user->display_name) !== ''
            ? $user->display_name
            : $identity->displayName();
        $user->email = $identity->email ?? $user->email;
        $user->last_seen_at = now();
        $user->save();

        return $user;
    }

    public function find(string $id): ?User
    {
        return User::find($id);
    }

    /** Only Apple has something to end. Google shows its list of apps to the person, who can take us off it. */
    public function canEndSignIn(User $user): bool
    {
        return $user->provider === 'apple' && $this->apple?->isReady() === true;
    }

    /** Null = this account did not come from Apple. */
    public function endSignIn(User $user, string $code, string $identityToken): ?bool
    {
        return $user->provider === 'apple' ? $this->apple?->revoke($code, $identityToken, $user->provider_subject) === true : null;
    }

    /**
     * Erasure, in the sense the GDPR means it. The account row goes, and the database takes
     * the hosted trips, every member row in them and the saved plans with it. In the trips of
     * others it would only forget whose row it is, and the name and the last position would stay:
     * those rows go first, as when the person leaves, and so does the name on a day they added.
     *
     * @param  list<TripMember>  $held  the rows this person holds a pass for. One from before they
     *                                  signed in is nobody's yet, and only the pass says it is theirs;
     *                                  one of somebody else's account stays.
     */
    public function delete(User $user, array $held = []): void
    {
        DB::transaction(function () use ($user, $held): void {
            $nobodys = array_filter($held, fn (TripMember $member) => $member->user_id === null);

            foreach (TripMember::where('user_id', $user->id)->get()->merge($nobodys) as $member) {
                $member->forgetWhoSetTheDay();
                $member->delete();
            }
            $user->delete();
        });
    }
}
