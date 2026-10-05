<?php

namespace App\Models;

use Carbon\CarbonImmutable;
use Illuminate\Database\Eloquent\Concerns\HasUuids;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;
use Illuminate\Database\Eloquent\Relations\HasMany;

/**
 * A group trip. Lives for as long as `expires_at` says and not a day longer.
 *
 * @property string $id
 * @property string $code
 * @property string $name
 * @property CarbonImmutable $expires_at
 * @property ?string $shared_plan_title
 * @property ?array<string, mixed> $shared_plan
 * @property ?string $shared_plan_set_by
 * @property ?CarbonImmutable $shared_plan_set_at
 */
class Trip extends Model
{
    use HasUuids;

    protected $fillable = [
        'host_user_id', 'code', 'name', 'expires_at',
        'shared_plan_title', 'shared_plan', 'shared_plan_set_by', 'shared_plan_set_at',
    ];

    protected $casts = [
        'expires_at' => 'immutable_datetime',
        'shared_plan' => 'array',
        'shared_plan_set_at' => 'immutable_datetime',
    ];

    public function host(): BelongsTo
    {
        return $this->belongsTo(User::class, 'host_user_id');
    }

    public function members(): HasMany
    {
        return $this->hasMany(TripMember::class);
    }

    public function hasExpired(): bool
    {
        return $this->expires_at->isPast();
    }

    /** @return array<string, mixed>|null */
    public function sharedPlan(): ?array
    {
        if ($this->shared_plan === null) {
            return null;
        }

        return [
            'title' => $this->shared_plan_title,
            'setBy' => $this->shared_plan_set_by,
            'setAt' => $this->shared_plan_set_at?->utc()->format('Y-m-d\TH:i:s\Z'),
            'plan' => $this->shared_plan,
        ];
    }
}
