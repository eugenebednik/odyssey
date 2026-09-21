<?php

namespace App\Services;

use Carbon\CarbonImmutable;
use Firebase\JWT\ExpiredException;
use Firebase\JWT\JWT;
use Firebase\JWT\Key;
use Illuminate\Support\Str;
use RuntimeException;
use UnexpectedValueException;

/**
 * Anonymous, stateless session tokens (HS256 JWT). The subject is a random id
 * that is never stored, so a token identifies a client session, not a person.
 */
class TokenService
{
    private const ALGORITHM = 'HS256';

    public function __construct(
        private readonly string $secret,
        private readonly int $ttl,
        private readonly string $issuer,
        private readonly string $audience,
    ) {
        if (strlen($this->secret) < 32) {
            throw new RuntimeException('The session secret must be at least 32 characters.');
        }
    }

    /** @return array{token: string, expiresAt: CarbonImmutable} */
    public function issue(string $client): array
    {
        $now = CarbonImmutable::now();
        $expiresAt = $now->addSeconds($this->ttl);

        $token = JWT::encode([
            'iss' => $this->issuer,
            'aud' => $this->audience,
            'sub' => (string) Str::uuid(),
            'cli' => $client,
            'iat' => $now->getTimestamp(),
            'nbf' => $now->getTimestamp(),
            'exp' => $expiresAt->getTimestamp(),
        ], $this->secret, self::ALGORITHM);

        return ['token' => $token, 'expiresAt' => $expiresAt];
    }

    /**
     * @return array<string, mixed> the verified claims
     *
     * @throws ExpiredException when expired
     * @throws \Throwable for any other invalid token
     */
    public function verify(string $token): array
    {
        // One clock for issuing and verifying (and a controllable one in tests). The
        // library's clock is a global, so always hand it back for other JWT users.
        JWT::$timestamp = CarbonImmutable::now()->getTimestamp();

        try {
            $claims = (array) JWT::decode($token, new Key($this->secret, self::ALGORITHM));
        } finally {
            JWT::$timestamp = null;
        }

        if (($claims['iss'] ?? null) !== $this->issuer || ($claims['aud'] ?? null) !== $this->audience) {
            throw new UnexpectedValueException('Token was not issued for this API.');
        }

        return $claims;
    }
}
