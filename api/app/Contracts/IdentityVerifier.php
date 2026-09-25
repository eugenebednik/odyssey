<?php

namespace App\Contracts;

use App\Domain\VerifiedIdentity;
use App\Exceptions\ApiException;

interface IdentityVerifier
{
    /**
     * Checks an identity token from Apple or Google and says who it belongs to.
     *
     * @throws ApiException when the token is not signed by the provider, is expired, or was
     *                      issued for some other application
     */
    public function verify(string $idToken): VerifiedIdentity;

    /** Which provider this verifier speaks for: 'apple' or 'google'. */
    public function provider(): string;
}
