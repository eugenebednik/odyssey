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
 * Stateless signed tokens (HS256 JWT). Nothing about them is stored server-side.
 *
 * Two kinds, told apart by the `typ` claim, which is checked on the way back in:
 *
 *  - session: how a client talks to the API at all. Anonymous by default, with a random
 *    subject that is never stored, so it identifies a client session rather than a person.
 *    Once someone signs in it also carries `uid` and lives much longer.
 *  - trip: proof that the holder is one particular member of one particular group trip. It
 *    ends on the day the trip is deleted (a new one is handed out when that moves), and a guest keeps it so that reloading does not make them a second
 *    pin on the map.
 *
 * `typ` matters more than it looks: both are signed with the same secret, so without it a trip
 * token would be accepted as a session token and vice versa.
 */
class TokenService
{
    private const ALGORITHM = 'HS256';

    public const TYPE_SESSION = 'session';

    public const TYPE_TRIP = 'trip';

    public function __construct(
        private readonly string $secret,
        private readonly int $ttl,
        private readonly string $issuer,
        private readonly string $audience,
        private readonly int $accountTtl = 2592000,
    ) {
        if (strlen($this->secret) < 32) {
            throw new RuntimeException('The session secret must be at least 32 characters.');
        }
    }

    /**
     * A session token. Signing in lengthens it: an anonymous session only has to outlive one
     * sitting, whereas being thrown back to a sign-in screen every hour would be miserable.
     *
     * @return array{token: string, expiresAt: CarbonImmutable}
     */
    public function issue(string $client, ?string $userId = null): array
    {
        $now = CarbonImmutable::now();
        $expiresAt = $now->addSeconds($userId === null ? $this->ttl : $this->accountTtl);

        $claims = [
            'typ' => self::TYPE_SESSION,
            'sub' => (string) Str::uuid(),
            'cli' => $client,
        ];

        if ($userId !== null) {
            $claims['uid'] = $userId;
        }

        return ['token' => $this->encode($claims, $now, $expiresAt), 'expiresAt' => $expiresAt];
    }

    /**
     * Proof of being one member of one trip. It dies with the trip, so a link that has expired
     * cannot be revived by a token someone kept.
     */
    public function issueTripToken(
        string $memberId,
        string $tripId,
        string $code,
        CarbonImmutable $expiresAt,
    ): string {
        $now = CarbonImmutable::now();

        return $this->encode([
            'typ' => self::TYPE_TRIP,
            'sub' => $memberId,
            'tid' => $tripId,
            // The code as well as the id: when the trip has been deleted there is no row left to
            // match an id against, and this is what lets a member be told their trip was ended
            // rather than being shown the same answer as a stranger guessing codes.
            'cod' => $code,
        ], $now, $expiresAt);
    }

    /**
     * @param  array<string, mixed>  $claims
     */
    private function encode(array $claims, CarbonImmutable $now, CarbonImmutable $expiresAt): string
    {
        return JWT::encode($claims + [
            'iss' => $this->issuer,
            'aud' => $this->audience,
            'iat' => $now->getTimestamp(),
            'nbf' => $now->getTimestamp(),
            'exp' => $expiresAt->getTimestamp(),
        ], $this->secret, self::ALGORITHM);
    }

    /**
     * @return array<string, mixed> the verified claims
     *
     * @throws ExpiredException when expired
     * @throws \Throwable for any other invalid token
     */
    public function verify(string $token, string $expectedType = self::TYPE_SESSION): array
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

        // Tokens issued before `typ` existed were all session tokens.
        if (($claims['typ'] ?? self::TYPE_SESSION) !== $expectedType) {
            throw new UnexpectedValueException('Token is not a '.$expectedType.' token.');
        }

        return $claims;
    }
}
