<?php

namespace App\Integrations\Mock;

use App\Contracts\IdentityVerifier;
use App\Domain\VerifiedIdentity;
use App\Exceptions\ApiException;

/**
 * Lets the whole sign-in path be exercised without Apple or Google credentials, the same way
 * MockPlaces stands in for Google Places.
 *
 * A mock token is "mock:<subject>" or "mock:<subject>:<email>". The subject is whatever you
 * put there, so two requests with the same token are the same person and different tokens are
 * different people — which is all the tests and local development need.
 *
 * Production refuses to boot with a mock provider (see AppServiceProvider), because a verifier
 * that believes whatever it is told is an open door to every account.
 */
class MockIdentity implements IdentityVerifier
{
    public function __construct(private readonly string $provider) {}

    public function provider(): string
    {
        return $this->provider;
    }

    public function verify(string $idToken): VerifiedIdentity
    {
        $parts = explode(':', $idToken);

        if (($parts[0] ?? '') !== 'mock' || trim($parts[1] ?? '') === '') {
            throw new ApiException(401, 'identity_rejected', 'That sign-in token could not be verified.');
        }

        $subject = trim($parts[1]);
        $email = trim($parts[2] ?? '');

        return new VerifiedIdentity(
            provider: $this->provider,
            subject: $subject,
            email: $email === '' ? null : $email,
            name: trim($parts[3] ?? '') ?: null,
        );
    }
}
