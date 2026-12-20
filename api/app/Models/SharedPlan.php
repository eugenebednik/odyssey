<?php

namespace App\Models;

use Carbon\CarbonImmutable;
use Illuminate\Database\Eloquent\Model;

/**
 * A day plan someone sent as a link. Belongs to nobody: sharing needs no account.
 *
 * @property string $id
 * @property string $title
 * @property array<string, mixed> $payload
 * @property CarbonImmutable $expires_at
 */
class SharedPlan extends Model
{
    public $incrementing = false;

    protected $keyType = 'string';

    protected $fillable = ['id', 'title', 'payload', 'expires_at'];

    protected $casts = [
        'payload' => 'array',
        'expires_at' => 'immutable_datetime',
    ];
}
