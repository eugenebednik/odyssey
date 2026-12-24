<?php

namespace App\Services;

use App\Exceptions\ApiException;
use App\Models\SavedPlan;
use App\Models\User;

/**
 * Day plans kept in an account before December 2026. No new ones are taken: they held where the
 * day started and had no end date. These can be read and deleted, and they go with the account.
 */
class SavedPlanService
{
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
