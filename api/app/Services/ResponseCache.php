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
        $ttl = $this->ttl($bucket);

        if ($ttl <= 0) {
            return $compute();
        }

        $key = $this->key($bucket, $keyParts);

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

    /**
     * What is kept for several requests at once. Those that are not kept are left out.
     *
     * @param  array<array-key, array<int|string, mixed>>  $keys  key parts per name
     * @return array<array-key, array<int|string, mixed>> per name
     */
    public function known(string $bucket, array $keys): array
    {
        if ($this->ttl($bucket) <= 0 || $keys === []) {
            return [];
        }

        $hashed = array_map(fn (array $parts) => $this->key($bucket, $parts), $keys);

        try {
            $hits = $this->cache->store($this->config['store'])->many(array_values($hashed));
        } catch (Throwable $e) {
            Log::warning('Cache read failed; continuing without cache.', ['error' => $e::class]);

            return [];
        }

        return array_filter(array_map(fn (string $key) => $hits[$key] ?? null, $hashed), 'is_array');
    }

    /**
     * Keeps several answers at once.
     *
     * @param  array<array-key, array<int|string, mixed>>  $keys  key parts per name
     * @param  array<array-key, array<int|string, mixed>>  $values  per name
     */
    public function keep(string $bucket, array $keys, array $values): void
    {
        if ($this->ttl($bucket) <= 0 || $values === []) {
            return;
        }

        $entries = [];
        foreach ($values as $name => $value) {
            $entries[$this->key($bucket, $keys[$name])] = $value;
        }

        try {
            $this->cache->store($this->config['store'])->putMany($entries, $this->ttl($bucket));
        } catch (Throwable $e) {
            Log::warning('Cache write failed.', ['error' => $e::class]);
        }
    }

    /** Seconds; 0 when nothing is to be kept. */
    private function ttl(string $bucket): int
    {
        return $this->config['enabled'] ? (int) ($this->config['ttl'][$bucket] ?? 0) : 0;
    }

    /** @param array<int|string, mixed> $parts */
    private function key(string $bucket, array $parts): string
    {
        return $this->config['prefix'].$bucket.':'.hash('sha256', json_encode($parts, JSON_THROW_ON_ERROR));
    }
}
