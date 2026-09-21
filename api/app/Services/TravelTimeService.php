<?php

namespace App\Services;

use App\Contracts\TravelTimeProvider;
use App\Domain\Coordinates;
use App\Integrations\Mock\EstimatedTravel;
use Illuminate\Support\Facades\Log;
use Throwable;

/** Walking / driving times from the traveller to a set of venues. */
class TravelTimeService
{
    public function __construct(
        private readonly TravelTimeProvider $provider,
        private readonly EstimatedTravel $fallback,
        private readonly ResponseCache $cache,
        private readonly int $coordinatePrecision,
    ) {}

    /**
     * @param  'walk'|'drive'  $mode
     * @param  array<string, Coordinates>  $destinations  keyed by venue id
     * @return array<string, mixed> the contract's response body
     */
    public function times(Coordinates $origin, string $mode, array $destinations): array
    {
        ksort($destinations);

        $computed = $this->cache->remember('travel', [
            'from' => $origin->rounded($this->coordinatePrecision)->toArray(),
            'mode' => $mode,
            'to' => array_map(fn (Coordinates $c) => $c->rounded(5)->toArray(), $destinations),
            'via' => $this->provider->name(),
        ], fn () => $this->compute($origin, $mode, $destinations),
            // Do not pin estimates that only exist because the routing API hiccuped.
            fn (array $value) => $value['source'] === $this->provider->name());

        $results = [];
        foreach ($computed['results'] as $id => $result) {
            $results[] = ['id' => (string) $id] + $result;
        }

        return ['mode' => $mode, 'source' => $computed['source'], 'results' => $results];
    }

    /**
     * @param  array<string, Coordinates>  $destinations
     * @return array{source: string, results: array<string, array{minutes: int, distanceMeters: int, estimated: bool}>}
     */
    private function compute(Coordinates $origin, string $mode, array $destinations): array
    {
        $source = $this->provider->name();

        try {
            $routed = $this->provider->matrix($origin, $mode, $destinations);
        } catch (Throwable $e) {
            Log::warning('Routing failed; estimating travel times.', ['error' => $e::class]);
            $routed = [];
            $source = $this->fallback->name();
        }

        // Anything the router could not reach still gets a straight-line estimate.
        $estimates = $this->fallback->matrix($origin, $mode, array_diff_key($destinations, $routed));
        $exact = $this->provider->name() !== $this->fallback->name();

        $results = [];
        foreach (array_keys($destinations) as $id) {
            $results[$id] = isset($routed[$id])
                ? $routed[$id] + ['estimated' => ! $exact]
                : $estimates[$id] + ['estimated' => true];
        }

        return ['source' => $source, 'results' => $results];
    }
}
