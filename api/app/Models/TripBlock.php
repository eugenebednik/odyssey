<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Concerns\HasUuids;
use Illuminate\Database\Eloquent\Model;

/**
 * Two people in a trip who do not see each other on the map, because one of them asked for it.
 *
 * @property string $member_id
 * @property string $blocked_member_id
 */
class TripBlock extends Model
{
    use HasUuids;

    public $timestamps = false;

    protected $fillable = ['trip_id', 'member_id', 'blocked_member_id'];
}
