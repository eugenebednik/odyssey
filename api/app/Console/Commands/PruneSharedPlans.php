<?php

namespace App\Console\Commands;

use App\Services\SharedPlanService;
use Illuminate\Console\Command;

/**
 * Deletes shared plan links past their 30 days. The API already refuses an expired one; this is
 * what keeps us from still holding it after we said we would not.
 */
class PruneSharedPlans extends Command
{
    protected $signature = 'plans:prune-shared';

    protected $description = 'Delete shared plan links that have expired';

    public function handle(SharedPlanService $plans): int
    {
        $count = $plans->prune();
        $this->info("Pruned {$count} expired shared plan(s).");

        return self::SUCCESS;
    }
}
