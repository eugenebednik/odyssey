<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

/**
 * One row per person in a trip, holding their latest position and nothing else.
 *
 * The position columns are overwritten on every ping and never appended to: there is no table
 * of past positions here, and that is deliberate. It means no one — not the host, not us, not
 * anyone who ever gets hold of the database — can reconstruct where somebody has been. The
 * privacy policy promises exactly this, so a future migration adding a history table would be
 * a change to what Odyssey is, not a schema tweak.
 */
return new class extends Migration
{
    public function up(): void
    {
        Schema::create('trip_members', function (Blueprint $table): void {
            $table->uuid('id')->primary();
            $table->foreignUuid('trip_id')->constrained('trips')->cascadeOnDelete();
            // Set when the member signed in; null for a guest who just opened the link.
            $table->foreignUuid('user_id')->nullable()->constrained('users')->nullOnDelete();
            $table->string('display_name');
            $table->boolean('is_host')->default(false);
            // Off until the person opts in, and switching it off erases the position below.
            $table->boolean('sharing')->default(false);

            $table->decimal('latitude', 9, 6)->nullable();
            $table->decimal('longitude', 9, 6)->nullable();
            $table->unsignedInteger('accuracy_m')->nullable();
            $table->timestamp('position_at')->nullable();

            $table->timestamps();

            $table->index('trip_id');
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('trip_members');
    }
};
