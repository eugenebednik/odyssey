<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

/**
 * The one day plan a group trip is sharing.
 *
 * On the trip rather than in a table of its own because a trip holds exactly one: a group goes
 * to one place at a time, and attaching a second plan replaces the first. It goes when the trip
 * goes, with no cascade to think about.
 *
 * `shared_plan_set_by` is a display name rather than a member id on purpose. It is the name
 * everyone in the trip already sees in the roster, it is what the sentence "Roman added this"
 * needs, and keeping it as text means the attribution survives that person leaving — whereas a
 * foreign key would either block their row from being deleted or quietly erase who planned the
 * day.
 */
return new class extends Migration
{
    public function up(): void
    {
        Schema::table('trips', function (Blueprint $table): void {
            $table->string('shared_plan_title')->nullable();
            // Validated and clamped on the way in, so this is our own shape rather than
            // whatever was posted.
            $table->json('shared_plan')->nullable();
            $table->string('shared_plan_set_by')->nullable();
            $table->timestamp('shared_plan_set_at')->nullable();
        });
    }

    public function down(): void
    {
        Schema::table('trips', function (Blueprint $table): void {
            $table->dropColumn(['shared_plan_title', 'shared_plan', 'shared_plan_set_by', 'shared_plan_set_at']);
        });
    }
};
