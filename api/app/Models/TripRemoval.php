<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Concerns\HasUuids;
use Illuminate\Database\Eloquent\Model;

/** An account that the organizer has removed from a trip, so that it does not come back into it. */
class TripRemoval extends Model
{
    use HasUuids;

    public $timestamps = false;

    protected $fillable = ['trip_id', 'user_id'];
}
