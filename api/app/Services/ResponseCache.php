<?php

namespace App\Services;

use Closure;
use Illuminate\Contracts\Cache\Factory as CacheFactory;
use Illuminate\Support\Facades\Log;
use Throwable;

/**
 * Expiring cache for expensive upstream work. Keys are one-way hashes of the
 * normalised request — no IPs, tokens or raw coordinates are written to the
 * store — and a cache outage degrades to "no cache", never to an error.
 */
class ResponseCache
{
    /** @param array{enabled: bool, store: ?string, prefix: string, ttl: array<string, int>} $config */
    public function __construct(
        private readonly CacheFactory $cache,
        private readonly array $config,
    ) {}

    /**
     * @template T of array
     *
     * @param  array<int|string, mixed>  $keyParts
     * @param  Closure(): T  $compute
     * @param  (Closure(T): bool)|null  $shouldStore  return false to skip caching a result
     * @return T
     */
    public function remember(string $bucket, array $keyParts, Closure $compute, ?Closure $shouldStore = null): array
    {
        $ttl = (int) ($this->config['ttl'][$bucket] ?? 0);

        if (! $this->config['enabled'] || $ttl <= 0) {
            return $compute();
        }

        $key = $this->config['prefix'].$bucket.':'.hash('sha256', json_encode($keyParts, JSON_THROW_ON_ERROR));

        try {
            $hit = $this->cache->store($this->config['store'])->get($key);
            if (is_array($hit)) {
                return $hit;
            }
        } catch (Throwable $e) {
            Log::warning('Cache read failed; continuing without cache.', ['error' => $e::class]);

            return $compute();
        }

        $value = $compute();

        if ($shouldStore === null || $shouldStore($value)) {
            try {
                $this->cache->store($this->config['store'])->put($key, $value, $ttl);
            } catch (Throwable $e) {
                Log::warning('Cache write failed.', ['error' => $e::class]);
            }
        }

        return $value;
    }
}
