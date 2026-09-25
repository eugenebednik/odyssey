<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Concerns\HasUuids;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\HasMany;

/**
 * Someone who signed in through Apple or Google. We never see or store a password.
 *
 * @property string $id
 * @property string $provider
 * @property string $provider_subject
 * @property string|null $email
 * @property string $display_name
 */
class User extends Model
{
    use HasUuids;

    protected $fillable = ['provider', 'provider_subject', 'email', 'display_name', 'last_seen_at'];

    protected $casts = ['last_seen_at' => 'immutable_datetime'];

    /** Trips this person hosts. Deleting the account takes them with it. */
    public function trips(): HasMany
    {
        return $this->hasMany(Trip::class, 'host_user_id');
    }

    public function savedPlans(): HasMany
    {
        return $this->hasMany(SavedPlan::class);
    }

    /** What the clients may see about their own account. */
    public function toProfile(): array
    {
        return [
            'id' => $this->id,
            'displayName' => $this->display_name,
            'email' => $this->email,
            'provider' => $this->provider,
        ];
    }
}
