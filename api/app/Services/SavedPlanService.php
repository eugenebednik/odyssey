<?php

namespace App\Services;

use App\Exceptions\ApiException;
use App\Models\SavedPlan;
use App\Models\User;

/**
 * Day plans someone signed in asked us to keep.
 *
 * Planning itself is still anonymous: nothing reaches this table unless a signed-in person
 * presses save. Everyone else plans exactly as before and we store nothing.
 */
class SavedPlanService
{
    private const MAX_PER_ACCOUNT = 50;

    public function __construct(private readonly int $maxPerAccount = self::MAX_PER_ACCOUNT) {}

    /** @param array<string, mixed> $payload */
    public function save(User $user, string $title, array $payload): SavedPlan
    {
        if ($user->savedPlans()->count() >= $this->maxPerAccount) {
            throw new ApiException(409, 'too_many_plans', 'You have saved as many plans as an account can hold. Delete one first.');
        }

        return SavedPlan::create([
            'user_id' => $user->id,
            'title' => $title,
            'payload' => $payload,
        ]);
    }

    /** @return list<array<string, mixed>> */
    public function listFor(User $user): array
    {
        return $user->savedPlans()
            ->orderByDesc('created_at')
            ->get()
            ->map(fn (SavedPlan $plan) => $this->present($plan))
            ->all();
    }

    public function delete(User $user, string $id): void
    {
        // Scoped to the owner, so an id belonging to somebody else reads as "not found"
        // rather than telling the caller it exists.
        $plan = $user->savedPlans()->whereKey($id)->first();

        if ($plan === null) {
            throw new ApiException(404, 'plan_not_found', 'That saved plan is not there.');
        }

        $plan->delete();
    }

    /** @return array<string, mixed> */
    public function present(SavedPlan $plan): array
    {
        return [
            'id' => $plan->id,
            'title' => $plan->title,
            'savedAt' => $plan->created_at?->utc()->format('Y-m-d\TH:i:s\Z'),
            'plan' => $plan->payload,
        ];
    }
}
