<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Concerns\HasUuids;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;

/**
 * A day plan someone asked us to keep.
 *
 * @property string $id
 * @property string $title
 * @property array $payload
 */
class SavedPlan extends Model
{
    use HasUuids;

    protected $fillable = ['user_id', 'title', 'payload'];

    protected $casts = ['payload' => 'array'];

    public function user(): BelongsTo
    {
        return $this->belongsTo(User::class);
    }
}
