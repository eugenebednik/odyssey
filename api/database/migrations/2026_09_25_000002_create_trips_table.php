<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

/**
 * A group trip: a short code someone can share, and a date it dies. Nothing here outlives
 * `expires_at` — trips:prune deletes the row, and the members cascade with it.
 */
return new class extends Migration
{
    public function up(): void
    {
        Schema::create('trips', function (Blueprint $table): void {
            $table->uuid('id')->primary();
            $table->foreignUuid('host_user_id')->constrained('users')->cascadeOnDelete();
            // The share slug. Short enough to read aloud, long enough not to be guessed —
            // see TripCode for the alphabet and why it omits look-alike characters.
            $table->string('code', 12)->unique();
            $table->string('name');
            $table->timestamp('expires_at')->index();
            $table->timestamps();
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('trips');
    }
};
