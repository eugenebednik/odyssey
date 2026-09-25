<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Concerns\HasUuids;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;

/**
 * One person in a trip, and where they are right now.
 *
 * Every position write overwrites the last. Nothing in this class appends, and nothing keeps a
 * previous value — see the migration for why that is a promise rather than an implementation
 * detail.
 *
 * @property string $id
 * @property string $display_name
 * @property bool $is_host
 * @property bool $sharing
 */
class TripMember extends Model
{
    use HasUuids;

    protected $fillable = ['trip_id', 'user_id', 'display_name', 'is_host', 'sharing'];

    protected $casts = [
        'is_host' => 'boolean',
        'sharing' => 'boolean',
        'latitude' => 'float',
        'longitude' => 'float',
        'accuracy_m' => 'integer',
        'position_at' => 'immutable_datetime',
    ];

    public function trip(): BelongsTo
    {
        return $this->belongsTo(Trip::class);
    }

    /** Replaces whatever was there. */
    public function putPosition(float $latitude, float $longitude, ?int $accuracyMetres): void
    {
        $this->forceFill([
            'latitude' => $latitude,
            'longitude' => $longitude,
            'accuracy_m' => $accuracyMetres,
            'position_at' => now(),
            'sharing' => true,
        ])->save();
    }

    /** Opting out is an erasure, not a flag: the coordinates go. */
    public function stopSharing(): void
    {
        $this->forceFill([
            'sharing' => false,
            'latitude' => null,
            'longitude' => null,
            'accuracy_m' => null,
            'position_at' => null,
        ])->save();
    }

    public function hasPosition(): bool
    {
        return $this->sharing && $this->latitude !== null && $this->longitude !== null;
    }
}
