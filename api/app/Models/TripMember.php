<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Builder;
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

    /** Stands in "Added by …" once the person who added it has left the trip or deleted their account. */
    public const string GONE = 'someone who left';

    private const array NO_POSITION = ['latitude' => null, 'longitude' => null, 'accuracy_m' => null, 'position_at' => null];

    private const array OFF_THE_MAP = ['sharing' => false] + self::NO_POSITION;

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

    /**
     * Replaces whatever was there. Unless sharing was switched off, or the trip ended, after this
     * request had read the row: then the position came too late, and must not stay behind.
     */
    public function putPosition(float $latitude, float $longitude, ?int $accuracyMetres): void
    {
        $this->overwrite([
            'latitude' => $latitude,
            'longitude' => $longitude,
            'accuracy_m' => $accuracyMetres,
            'position_at' => now(),
            'sharing' => true,
        ], self::where('sharing', (bool) $this->sharing));
    }

    /**
     * Opting out is an erasure, not a flag: the coordinates go. Also those that another request wrote
     * after this one had read the row, which save() would not see.
     */
    public function stopSharing(): void
    {
        $this->overwrite(self::OFF_THE_MAP, self::query());
    }

    /** @param  Builder<self>  $if */
    private function overwrite(array $columns, Builder $if): void
    {
        if ($if->whereKey($this->getKey())->update($columns) > 0) {
            $this->forceFill($columns)->syncOriginal();
        }
    }

    /**
     * The same erasure for everybody in these trips at once.
     *
     * @param  Builder<Trip>  $trips
     */
    public static function takeOffTheMap(Builder $trips): void
    {
        self::whereIn('trip_id', $trips->select('id'))
            ->where(fn (Builder $member) => $member->where('sharing', true)->orWhereNotNull('latitude'))
            ->update(self::OFF_THE_MAP);
    }

    /**
     * Erases every position that is too old to be shown to anybody, in all trips. `sharing` stays: a
     * phone that was away for a while goes on sharing when it is back.
     */
    public static function forgetOldPositions(): void
    {
        self::where('position_at', '<=', now()->subSeconds((int) config('odyssey.trips.position_max_age_seconds')))
            ->update(self::NO_POSITION);
    }

    /**
     * Takes this person's name off the day they gave the trip; the day itself stays for the others.
     * A name is all the trip holds of them (see the migration), so if somebody still there has the
     * same one, it stays: it is that person's name too. The apps need a word there, never null.
     */
    public function forgetWhoSetTheDay(): void
    {
        $shared = self::where('trip_id', $this->trip_id)->whereKeyNot($this->id)->where('display_name', $this->display_name)->exists();

        if (! $shared) {
            Trip::whereKey($this->trip_id)->where('shared_plan_set_by', $this->display_name)->update(['shared_plan_set_by' => self::GONE]);
        }
    }

    public function hasPosition(): bool
    {
        return $this->sharing && $this->latitude !== null && $this->longitude !== null;
    }
}
