<?php

namespace App\Services;

use App\Contracts\RoutePlanner;
use App\Domain\Coordinates;
use App\Domain\Timetable;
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
    public function __construct(private readonly RoutePlanner $routes) {}

    /**
     * @param  'walk'|'drive'  $mode
     * @return array<string, mixed>
     */
    public function toNextStop(Trip $trip, Coordinates $origin, string $mode, CarbonImmutable $localTime, ?int $stopIndex = null): array
    {
        $stops = $this->stops($trip);

        $index = $stopIndex ?? self::nextByClock($trip->shared_plan, self::minuteOfPlan($trip->shared_plan, $localTime));
        $stop = $stops[$index] ?? null;

        if ($stop === null) {
            throw new ApiException(422, 'validation_failed', 'That stop is not in this trip\'s plan.');
        }

        // Never through the ResponseCache: the line begins where the person stands, and somebody who
        // walks asks again and again. Kept answers would be a trail of positions.
        $leg = $this->routes->leg($origin, new Coordinates((float) $stop['lat'], (float) $stop['lng']), $mode);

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

        return $days * Timetable::DAY + $now->hour * 60 + $now->minute;
    }

    /**
     * The stop the group is due at now, or the next one they are due at.
     *
     * Past the last departure everyone is still sent to the final stop: the group has not
     * evaporated, and "you have missed everything" helps nobody find them.
     *
     * @param  array<string, mixed>  $plan
     * @param  int  $now  see minuteOfPlan()
     */
    private static function nextByClock(array $plan, int $now): int
    {
        $times = Timetable::of($plan);
        $start = Timetable::minuteOf($plan['startTime'] ?? null) ?? $times[0]['arrive'] ?? $times[0]['depart'] ?? 0;
        $end = Timetable::end($plan);

        // Without a date, half past midnight is the end of last night rather than the wait for
        // tonight, as long as that end is the nearer of the two.
        if (! isset($plan['date']) && $end >= Timetable::DAY && $now + Timetable::DAY - $end < $start - $now) {
            $now += Timetable::DAY;
        }

        foreach ($times as $index => ['depart' => $depart]) {
            // No timetable at all: the start is the only answer anyone can give.
            if ($depart === null || $now < $depart) {
                return $index;
            }
        }

        return max(0, count($times) - 1);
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
