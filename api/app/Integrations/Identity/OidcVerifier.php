<?php

namespace App\Integrations\Identity;

use App\Contracts\IdentityVerifier;
use App\Domain\VerifiedIdentity;
use App\Exceptions\ApiException;
use Firebase\JWT\JWK;
use Firebase\JWT\JWT;
use Firebase\JWT\Key;
use Illuminate\Contracts\Cache\Repository as Cache;
use Illuminate\Http\Client\Factory as Http;
use Throwable;

/**
 * Verifies an OpenID Connect identity token against the provider's published signing keys.
 *
 * Apple and Google differ only in their issuer, key endpoint and audiences, so both are this
 * class with different arguments.
 *
 * What matters here is that we check the signature ourselves rather than trusting the client.
 * An identity token is a bearer of someone's identity: if we accepted an unverified one, anyone
 * could post a handmade token naming any subject and become that account.
 */
class OidcVerifier implements IdentityVerifier
{
    /**
     * @param  list<string>  $issuers  the `iss` values the provider may use
     * @param  list<string>  $audiences  our own client ids — a token minted for a different app
     *                                   is not ours to accept, even if it is genuine
     */
    public function __construct(
        private readonly Http $http,
        private readonly Cache $cache,
        private readonly string $provider,
        private readonly array $issuers,
        private readonly array $audiences,
        private readonly string $jwksUrl,
        private readonly int $timeout = 6,
        private readonly int $keyTtl = 86400,
    ) {}

    public function provider(): string
    {
        return $this->provider;
    }

    public function verify(string $idToken): VerifiedIdentity
    {
        if ($this->audiences === []) {
            throw new ApiException(503, 'sign_in_unavailable', 'Signing in with '.$this->provider.' is not configured.');
        }

        $claims = $this->decode($idToken, $this->keys());

        $issuer = (string) ($claims['iss'] ?? '');
        if (! in_array($issuer, $this->issuers, true)) {
            throw new ApiException(401, 'identity_rejected', 'That sign-in token came from somewhere unexpected.');
        }

        // `aud` is a string for both providers today, but the spec allows a list.
        $audience = $claims['aud'] ?? null;
        $audiences = is_array($audience) ? array_map('strval', $audience) : [(string) $audience];
        $ours = array_values(array_intersect($audiences, $this->audiences));
        if ($ours === []) {
            throw new ApiException(401, 'identity_rejected', 'That sign-in token was issued for a different app.');
        }

        $subject = trim((string) ($claims['sub'] ?? ''));
        if ($subject === '') {
            throw new ApiException(401, 'identity_rejected', 'That sign-in token names no one.');
        }

        // An address the provider has not verified is not evidence of anything, so it is not
        // kept. Apple's `email_verified` arrives as a string on some tokens.
        $verified = filter_var($claims['email_verified'] ?? false, FILTER_VALIDATE_BOOL);
        $email = $verified ? (string) ($claims['email'] ?? '') : '';

        return new VerifiedIdentity(
            provider: $this->provider,
            subject: $subject,
            email: $email === '' ? null : $email,
            name: $this->nameFrom($claims),
            audience: $ours[0],
        );
    }

    /** @param array<string, mixed> $claims */
    private function nameFrom(array $claims): ?string
    {
        foreach (['name', 'given_name'] as $key) {
            $value = trim((string) ($claims[$key] ?? ''));
            if ($value !== '') {
                return $value;
            }
        }

        return null;
    }

    /**
     * @param  array<string, Key>  $keys
     * @return array<string, mixed>
     */
    private function decode(string $idToken, array $keys): array
    {
        try {
            return (array) JWT::decode($idToken, $keys);
        } catch (Throwable) {
            // Never surface the library's message: it can echo token contents back to a caller.
            throw new ApiException(401, 'identity_rejected', 'That sign-in token could not be verified.');
        }
    }

    /**
     * The provider's signing keys, cached because they rotate slowly and every sign-in would
     * otherwise wait on a round trip.
     *
     * @return array<string, Key>
     */
    private function keys(): array
    {
        $jwks = $this->cache->remember(
            'identity.jwks.'.$this->provider,
            $this->keyTtl,
            function (): array {
                $response = $this->http->timeout($this->timeout)->get($this->jwksUrl);

                if (! $response->successful()) {
                    throw new ApiException(503, 'sign_in_unavailable', 'Could not reach '.$this->provider.' to check the sign-in.');
                }

                return (array) $response->json();
            }
        );

        try {
            return JWK::parseKeySet($jwks);
        } catch (Throwable) {
            throw new ApiException(503, 'sign_in_unavailable', 'Could not read '.$this->provider."'s signing keys.");
        }
    }
}
