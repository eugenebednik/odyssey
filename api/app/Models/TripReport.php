<?php

namespace App\Models;

use App\Domain\ReportReason;
use Illuminate\Database\Eloquent\Concerns\HasUuids;
use Illuminate\Database\Eloquent\Model;

/**
 * One member's report to the organizer, about a person or, without one, about the day on the trip.
 *
 * @property string $member_id who reported it, shown to nobody
 * @property ?string $about_member_id
 * @property ReportReason $reason
 */
class TripReport extends Model
{
    use HasUuids;

    public $timestamps = false;

    protected $fillable = ['trip_id', 'member_id', 'about_member_id', 'reason'];

    protected $casts = ['reason' => ReportReason::class];
}
