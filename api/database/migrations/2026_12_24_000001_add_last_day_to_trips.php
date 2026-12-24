<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

/**
 * When a group trip is over: its last day, the zone that date is in, and the moment worked out from
 * the two. All of it is about the trip and nothing about anybody in it. A trip from before has none of
 * them and goes on as it was, until `expires_at`.
 *
 * `last_day` is a date at the place and not an instant, so it is read and written as "2026-12-28".
 */
return new class extends Migration
{
    public function up(): void
    {
        Schema::table('trips', function (Blueprint $table): void {
            $table->date('last_day')->nullable();
            $table->string('time_zone', 64)->nullable();
            $table->timestamp('ends_at')->nullable();
        });
    }

    public function down(): void
    {
        Schema::table('trips', function (Blueprint $table): void {
            $table->dropColumn(['last_day', 'time_zone', 'ends_at']);
        });
    }
};
