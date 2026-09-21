<?php

namespace App\Integrations\Google;

use App\Exceptions\UpstreamException;
use Firebase\JWT\JWT;
use Illuminate\Contracts\Cache\Repository as Cache;
use Illuminate\Http\Client\Factory as Http;
use InvalidArgumentException;
use Throwable;

/**
 * Credentials for Google Maps Platform web services: an API key, a service
 * account, or both. With a service account the APIs that support OAuth
 * (Places, Routes, Weather) get short-lived bearer tokens and the long-lived
 * key is only used where Google offers nothing else (Geocoding).
 */
class GoogleAuth
{
    private const SCOPE = 'https://www.googleapis.com/auth/cloud-platform';

    private const CACHE_KEY = 'ody:google:access-token:';

    /** @param array{client_email: string, private_key: string, token_uri?: string, project_id?: string}|null $serviceAccount */
    public function __construct(
        private readonly ?string $apiKey = null,
        private readonly ?array $serviceAccount = null,
        private readonly ?Http $http = null,
        private readonly ?Cache $cache = null,
        private readonly string $preference = 'auto', // auto | api_key | service_account
    ) {}

    public static function withApiKey(string $apiKey): self
    {
        return new self($apiKey);
    }

    /**
     * Accepts the JSON key file's contents (raw or base64) or a path to it.
     *
     * @return array<string, mixed>|null
     */
    public static function parseServiceAccount(?string $jsonOrBase64, ?string $file): ?array
    {
        $raw = null;
        if (is_string($jsonOrBase64) && trim($jsonOrBase64) !== '') {
            $raw = trim($jsonOrBase64);
            if ($raw[0] !== '{') {
                $raw = (string) base64_decode($raw, true);
            }
        } elseif (is_string($file) && $file !== '') {
            if (! is_readable($file)) {
                throw new InvalidArgumentException('GOOGLE_SERVICE_ACCOUNT_FILE is not readable.');
            }
            $raw = (string) file_get_contents($file);
        }

        if ($raw === null) {
            return null;
        }

        $data = json_decode($raw, true);
        if (! is_array($data) || ($data['type'] ?? null) !== 'service_account' || empty($data['client_email']) || empty($data['private_key'])) {
            throw new InvalidArgumentException('The Google service account credentials are not a valid service-account JSON key.');
        }

        return $data;
    }

    public function apiKey(): ?string
    {
        return $this->apiKey !== null && $this->apiKey !== '' ? $this->apiKey : null;
    }

    public function usesServiceAccount(): bool
    {
        return $this->serviceAccount !== null && $this->preference !== 'api_key';
    }

    /** Can OAuth-capable APIs (Places, Routes, Weather) be called at all? */
    public function isConfigured(): bool
    {
        return $this->usesServiceAccount() || ($this->apiKey() !== null && $this->preference !== 'service_account');
    }

    /**
     * Headers authenticating a request to an OAuth-capable Google API.
     *
     * @return array<string, string>
     */
    public function headers(): array
    {
        if (! $this->usesServiceAccount()) {
            return ['X-Goog-Api-Key' => (string) $this->apiKey()];
        }

        $headers = ['Authorization' => 'Bearer '.$this->accessToken()];
        if (! empty($this->serviceAccount['project_id'])) {
            // Bills and rate-limits the call against our project.
            $headers['X-Goog-User-Project'] = $this->serviceAccount['project_id'];
        }

        return $headers;
    }

    private function accessToken(): string
    {
        $cacheKey = self::CACHE_KEY.hash('sha256', $this->serviceAccount['client_email']);

        $cached = $this->cache?->get($cacheKey);
        if (is_string($cached) && $cached !== '') {
            return $cached;
        }

        $tokenUri = $this->serviceAccount['token_uri'] ?? 'https://oauth2.googleapis.com/token';
        $now = time();

        try {
            $assertion = JWT::encode([
                'iss' => $this->serviceAccount['client_email'],
                'scope' => self::SCOPE,
                'aud' => $tokenUri,
                'iat' => $now,
                'exp' => $now + 3600,
            ], $this->serviceAccount['private_key'], 'RS256');

            $response = $this->http->asForm()->timeout(8)->connectTimeout(5)->post($tokenUri, [
                'grant_type' => 'urn:ietf:params:oauth:grant-type:jwt-bearer',
                'assertion' => $assertion,
            ]);
        } catch (Throwable $e) {
            throw new UpstreamException('google-auth', 'Could not sign or send the token request ('.$e::class.').');
        }

        $token = $response->json('access_token');
        if ($response->failed() || ! is_string($token) || $token === '') {
            throw new UpstreamException('google-auth', 'Token exchange failed: HTTP '.$response->status().' '.$response->json('error', ''));
        }

        $this->cache?->put($cacheKey, $token, max(60, (int) $response->json('expires_in', 3600) - 120));

        return $token;
    }
}
