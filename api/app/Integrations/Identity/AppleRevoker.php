<?php

namespace App\Integrations\Identity;

use App\Contracts\IdentityVerifier;
use App\Contracts\SignInRevoker;
use Carbon\CarbonImmutable;
use Firebase\JWT\JWT;
use Illuminate\Http\Client\Factory as Http;
use Illuminate\Support\Facades\Log;
use Throwable;

/**
 * Apple asks apps that delete an account to end its Sign in with Apple as well.
 *
 * That takes a token of the person's, and Odyssey keeps none. So whoever deletes their account confirms
 * once more at Apple; the code that comes of it is good once and for five minutes, is exchanged for a token
 * here, and the token is handed straight back to be revoked. Nothing of it is stored or logged.
 */
class AppleRevoker implements SignInRevoker
{
    private const string TOKEN_URL = 'https://appleid.apple.com/auth/token';

    private const string REVOKE_URL = 'https://appleid.apple.com/auth/revoke';

    /**
     * @param  ?IdentityVerifier  $apple  null when signing in with Apple is not set up
     * @param  string  $privateKey  the .p8 file, as it is or in base64
     * @param  string  $webAddress  where the website asks Apple from; it is part of the exchange there
     */
    public function __construct(
        private readonly Http $http,
        private readonly ?IdentityVerifier $apple,
        private readonly string $teamId,
        private readonly string $keyId,
        private readonly string $privateKey,
        private readonly string $webAddress,
        private readonly int $timeout = 6,
    ) {}

    public function isReady(): bool
    {
        return $this->apple !== null && $this->teamId !== '' && $this->keyId !== '' && $this->privateKey !== '';
    }

    public function revoke(string $code, string $identityToken, string $subject): bool
    {
        if (! $this->isReady() || $code === '' || $identityToken === '') {
            return false;
        }

        try {
            $identity = $this->apple->verify($identityToken);
            // Somebody else's Apple account, on a phone two people share: that link is not theirs to end.
            if ($identity->subject !== $subject || $identity->audience === null) {
                return false;
            }

            $client = ['client_id' => $identity->audience, 'client_secret' => $this->secretFor($identity->audience)];
            $token = $this->tokenFor($code, $client);

            return $token !== null
                && $this->ask(self::REVOKE_URL, $client + ['token' => $token, 'token_type_hint' => 'refresh_token']) !== null;
        } catch (Throwable $e) {
            // The class says what kind of trouble it was. The message could hold the code or the key.
            Log::warning('Sign in with Apple could not be ended.', ['reason' => $e::class]);

            return false;
        }
    }

    /** @param  array<string, string>  $client */
    private function tokenFor(string $code, array $client): ?string
    {
        // An app asks Apple without an address, and then none may be named here either.
        $web = str_ends_with($client['client_id'], '.web') ? ['redirect_uri' => $this->webAddress] : [];
        $answer = $this->ask(self::TOKEN_URL, $client + $web + ['grant_type' => 'authorization_code', 'code' => $code]);
        $token = $answer['refresh_token'] ?? null;

        return is_string($token) && $token !== '' ? $token : null;
    }

    /**
     * @param  array<string, string>  $form
     * @return array<string, mixed>|null null = Apple said no
     */
    private function ask(string $url, array $form): ?array
    {
        $response = $this->http->asForm()->timeout($this->timeout)->connectTimeout(5)->post($url, $form);

        if (! $response->successful()) {
            Log::warning('Apple did not take a request to end a sign-in.', ['step' => basename($url), 'status' => $response->status()]);

            return null;
        }

        return (array) $response->json();
    }

    private function secretFor(string $clientId): string
    {
        $now = CarbonImmutable::now();
        $key = str_contains($this->privateKey, 'BEGIN') ? str_replace('\n', "\n", $this->privateKey) : (string) base64_decode($this->privateKey, true);

        return JWT::encode([
            'iss' => $this->teamId, 'iat' => $now->getTimestamp(), 'exp' => $now->addMinutes(5)->getTimestamp(),
            'aud' => 'https://appleid.apple.com', 'sub' => $clientId,
        ], $key, 'ES256', $this->keyId);
    }
}
