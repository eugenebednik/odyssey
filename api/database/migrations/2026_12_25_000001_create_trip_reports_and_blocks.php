<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

/**
 * What a group needs to deal with somebody who should not be in it: reports for the organizer, blocks
 * people set for themselves, and a way to keep out whoever was removed.
 *
 * A row says who did it to whom in which trip, and a report the reason, chosen from a short list. No
 * words of anybody's own and no times: nothing here is a diary of a quarrel. All of it hangs on the rows
 * of the two people and of the trip, so it goes with any of them.
 */
return new class extends Migration
{
    public function up(): void
    {
        Schema::table('trips', function (Blueprint $table): void {
            $table->boolean('invite_open')->default(true);
        });

        Schema::create('trip_reports', function (Blueprint $table): void {
            $table->uuid('id')->primary();
            $table->foreignUuid('trip_id')->constrained('trips')->cascadeOnDelete();
            // Who reported it. Only to count one person once; it is shown to nobody.
            $table->foreignUuid('member_id')->constrained('trip_members')->cascadeOnDelete();
            // Null when it is about the day on the trip.
            $table->foreignUuid('about_member_id')->nullable()->constrained('trip_members')->cascadeOnDelete();
            $table->string('reason', 20);

            $table->index('trip_id');
        });

        Schema::create('trip_blocks', function (Blueprint $table): void {
            $table->uuid('id')->primary();
            $table->foreignUuid('trip_id')->constrained('trips')->cascadeOnDelete();
            $table->foreignUuid('member_id')->constrained('trip_members')->cascadeOnDelete();
            $table->foreignUuid('blocked_member_id')->constrained('trip_members')->cascadeOnDelete();

            $table->unique(['member_id', 'blocked_member_id']);
            $table->index('trip_id');
        });

        // Accounts the organizer has removed. A guest has none, which is why the invite closes as well.
        Schema::create('trip_removals', function (Blueprint $table): void {
            $table->uuid('id')->primary();
            $table->foreignUuid('trip_id')->constrained('trips')->cascadeOnDelete();
            $table->foreignUuid('user_id')->constrained('users')->cascadeOnDelete();

            $table->unique(['trip_id', 'user_id']);
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('trip_removals');
        Schema::dropIfExists('trip_blocks');
        Schema::dropIfExists('trip_reports');
        Schema::table('trips', function (Blueprint $table): void {
            $table->dropColumn('invite_open');
        });
    }
};
