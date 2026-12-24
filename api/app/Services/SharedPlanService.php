<?php

namespace App\Services;

use App\Domain\PlanCode;
use App\Exceptions\ApiException;
use App\Models\SharedPlan;
use Carbon\CarbonImmutable;

/**
 * Day plans sent as a link.
 *
 * Pressing Share is the request to keep one, so nothing is stored before it, and what is stored
 * is only what the person receiving the link needs. The sharer's starting point is the thing to
 * keep out: a plan is a loop from where they stood, so its route and its first and last legs
 * would say where that was. `clean()` rebuilds the plan from a short list of fields, which keeps
 * out anything a client sends beyond them, including a future one that sends too much.
 */
class SharedPlanService
{
    public const LIFETIME_DAYS = 30;

    /** @param array<string, mixed> $config the `odyssey.trips` block, for `web_url` */
    public function __construct(private readonly array $config) {}

    /** @param array<string, mixed> $plan */
    public function share(string $title, array $plan): SharedPlan
    {
        // A collision in 30^10 is not going to happen, but a retry costs nothing and a primary
        // key error would be a confusing thing to show someone pressing Share.
        for ($attempt = 0; $attempt < 3; $attempt++) {
            $id = PlanCode::generate();
            if (! SharedPlan::whereKey($id)->exists()) {
                break;
            }
        }

        return SharedPlan::create([
            'id' => $id,
            'title' => $title,
            'payload' => self::clean(self::datedByFirstStop($plan)),
            'expires_at' => CarbonImmutable::now()->addDays(self::LIFETIME_DAYS),
        ]);
    }

    public function find(string $id): SharedPlan
    {
        $plan = PlanCode::looksValid($id)
            ? SharedPlan::whereKey($id)->where('expires_at', '>', CarbonImmutable::now())->first()
            : null;

        // Expired and never-existed answer alike, so a stranger learns nothing from either.
        if ($plan === null) {
            throw new ApiException(404, 'shared_plan_not_found', 'That plan link has expired or is not valid.');
        }

        return $plan;
    }

    /** @return array<string, mixed> */
    public function present(SharedPlan $plan, bool $withPlan = true): array
    {
        $shown = [
            'id' => $plan->id,
            'shareUrl' => PlanCode::shareUrl((string) $this->config['web_url'], $plan->id),
            'expiresAt' => $plan->expires_at->utc()->format('Y-m-d\TH:i:s\Z'),
        ];

        if (! $withPlan) {
            return $shown;
        }

        return [
            'id' => $plan->id,
            'title' => $plan->title,
            'shareUrl' => $shown['shareUrl'],
            'sharedAt' => $plan->created_at?->utc()->format('Y-m-d\TH:i:s\Z'),
            'expiresAt' => $shown['expiresAt'],
            'plan' => $plan->payload,
        ];
    }

    /** Deletes the plans past their 30 days. Returns how many went. */
    public function prune(): int
    {
        return SharedPlan::where('expires_at', '<=', CarbonImmutable::now())->delete();
    }

    /**
     * A day that sets off at 23:55 has its first stop on the next morning, and only `startTime` tells.
     * A link does not keep that one: with the time of the first stop it says how far from there the
     * sharer started. So the date becomes that of the first stop, and the times climb from it.
     *
     * @param  array<string, mixed>  $plan
     * @return array<string, mixed>
     */
    private static function datedByFirstStop(array $plan): array
    {
        $first = $plan['stops'][0]['arrive'] ?? $plan['stops'][0]['depart'] ?? null;

        if (isset($plan['date'], $plan['startTime'], $first) && $first < $plan['startTime']) {
            $plan['date'] = CarbonImmutable::parse($plan['date'])->addDay()->format('Y-m-d');
        }

        return $plan;
    }

    /**
     * The plan as it will be stored: these fields and no others, each already validated.
     *
     * @param  array<string, mixed>  $plan
     * @return array<string, mixed>
     */
    public static function clean(array $plan): array
    {
        $stops = [];
        foreach ((array) ($plan['stops'] ?? []) as $stop) {
            $kept = [
                'name' => (string) $stop['name'],
                'lat' => round((float) $stop['lat'], 6),
                'lng' => round((float) $stop['lng'], 6),
            ];
            foreach (['kind', 'arrive', 'depart'] as $optional) {
                if (isset($stop[$optional]) && $stop[$optional] !== '') {
                    $kept[$optional] = (string) $stop[$optional];
                }
            }
            $stops[] = $kept;
        }

        $clean = ['stops' => $stops];
        foreach (['date', 'mode'] as $optional) {
            if (isset($plan[$optional]) && $plan[$optional] !== '') {
                $clean[$optional] = (string) $plan[$optional];
            }
        }

        return $clean;
    }
}
