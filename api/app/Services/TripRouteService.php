<?php

namespace App\Services;

use App\Contracts\RoutePlanner;
use App\Domain\Coordinates;
use App\Exceptions\ApiException;
use App\Models\Trip;
use Carbon\CarbonImmutable;

/**
 * A member's own way to where the group is going.
 *
 * The trip's plan is a loop from whoever made it — their starting point, their order, their
 * geometry. For anyone else it answers the wrong question. This answers the right one: which
 * stop should I be at, and how do I get there from where I am standing?
 *
 * Deciding *which* stop lives here rather than in each client, because three clients each
 * reading a timetable is three chances to disagree about where the group is. For the same reason
 * "now" is read off the clock at the place of the plan, not off the phone of whoever asks: one
 * that is still on the time at home would send its owner to another stop than everybody else.
 */
class TripRouteService
{
    /** Minutes in one. */
    private const DAY = 1440;

    public function __construct(private readonly RoutePlanner $routes, private readonly ResponseCache $cache) {}

    /**
     * @param  'walk'|'drive'  $mode
     * @return array<string, mixed>
     */
    public function toNextStop(Trip $trip, Coordinates $origin, string $mode, CarbonImmutable $localTime, ?int $stopIndex = null): array
    {
        $stops = $this->stops($trip);

        $index = $stopIndex ?? self::nextByClock($stops, self::minuteOfPlan($trip->shared_plan, $localTime), $trip->shared_plan);
        $stop = $stops[$index] ?? null;

        if ($stop === null) {
            throw new ApiException(422, 'validation_failed', 'That stop is not in this trip\'s plan.');
        }

        $leg = $this->way($origin, new Coordinates((float) $stop['lat'], (float) $stop['lng']), $mode);

        return [
            'stop' => [
                'index' => $index,
                'name' => $stop['name'],
                'lat' => (float) $stop['lat'],
                'lng' => (float) $stop['lng'],
                'arrive' => $stop['arrive'] ?? null,
                'depart' => $stop['depart'] ?? null,
            ],
            'minutes' => $leg['minutes'] ?? self::straightLineMinutes($origin, $stop, $mode),
            'distanceMeters' => $leg['distanceMeters'] ?? self::metresBetween($origin, $stop),
            'encodedPolyline' => $leg['encodedPolyline'] ?? null,
            'estimated' => $leg === null,
        ];
    }

    /**
     * The way there. Whoever asks twice from the same spot, to the metre, gets the same answer
     * without another call: every one of them is paid for.
     *
     * @return array{minutes: int, distanceMeters: int, encodedPolyline: ?string}|null
     */
    private function way(Coordinates $from, Coordinates $to, string $mode): ?array
    {
        $key = ['way', $this->routes->name(), $mode, $from->rounded(5)->toArray(), $to->rounded(5)->toArray()];

        return $this->cache->remember('travel', $key, fn () => ['leg' => $this->routes->leg($from, $to, $mode)], fn (array $answer) => $answer['leg'] !== null)['leg'];
    }

    /**
     * Minutes since midnight of the day the plan is for: below 0 before that day, above 1440
     * after it. A plan without a date is taken to be for today.
     *
     * @param  array<string, mixed>  $plan
     */
    private static function minuteOfPlan(array $plan, CarbonImmutable $localTime): int
    {
        $now = isset($plan['timeZone']) ? CarbonImmutable::now((string) $plan['timeZone']) : $localTime;
        $days = isset($plan['date'])
            ? (int) round((strtotime($now->format('Y-m-d').' UTC') - strtotime($plan['date'].' UTC')) / 86_400)
            : 0;

        return $days * self::DAY + $now->hour * 60 + $now->minute;
    }

    /**
     * The stop the group is due at now, or the next one they are due at.
     *
     * Past the last departure everyone is still sent to the final stop: the group has not
     * evaporated, and "you have missed everything" helps nobody find them.
     *
     * The timetable is clock times only, so one that goes past midnight starts again at 00:00
     * halfway. Read as minutes that keep climbing, 00:23 comes after 23:41 and not before it. They
     * climb from the time the day starts at, if the plan says it: one that sets off at 23:50 has its
     * very first stop on the next morning.
     *
     * @param  list<array<string, mixed>>  $stops
     * @param  int  $now  see minuteOfPlan()
     * @param  array<string, mixed>  $plan
     */
    private static function nextByClock(array $stops, int $now, array $plan): int
    {
        $departs = [];
        $setOff = self::minuteOf($plan['startTime'] ?? null);
        $previous = $setOff ?? 0;
        foreach ($stops as $stop) {
            $depart = self::minuteOf($stop['depart'] ?? null);
            while ($depart !== null && $depart < $previous) {
                $depart += self::DAY;
            }
            $departs[] = $depart;
            $previous = $depart ?? $previous;
        }

        $start = $setOff ?? self::minuteOf($stops[0]['arrive'] ?? null) ?? $departs[0] ?? 0;

        // Without a date, half past midnight is the end of last night rather than the wait for
        // tonight, as long as that end is the nearer of the two.
        if (! isset($plan['date']) && $previous >= self::DAY && $now + self::DAY - $previous < $start - $now) {
            $now += self::DAY;
        }

        foreach ($departs as $index => $depart) {
            // No timetable at all: the start is the only answer anyone can give.
            if ($depart === null || $now < $depart) {
                return $index;
            }
        }

        return max(0, count($stops) - 1);
    }

    private static function minuteOf(mixed $clock): ?int
    {
        return is_string($clock) ? (int) substr($clock, 0, 2) * 60 + (int) substr($clock, 3, 2) : null;
    }

    /** @return list<array<string, mixed>> */
    private function stops(Trip $trip): array
    {
        $stops = $trip->shared_plan['stops'] ?? null;

        if (! is_array($stops) || $stops === []) {
            throw new ApiException(409, 'no_shared_plan', 'This trip has no plan to go to yet.');
        }

        return array_values($stops);
    }

    /** @param array<string, mixed> $stop */
    private static function metresBetween(Coordinates $origin, array $stop): int
    {
        return (int) round($origin->distanceTo(new Coordinates((float) $stop['lat'], (float) $stop['lng'])));
    }

    /** @param array<string, mixed> $stop */
    private static function straightLineMinutes(Coordinates $origin, array $stop, string $mode): int
    {
        $metres = self::metresBetween($origin, $stop);
        $metresPerMinute = $mode === 'drive' ? 500 : 80;

        return max(1, (int) round($metres / $metresPerMinute));
    }
}
