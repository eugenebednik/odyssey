<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

/**
 * A day plan someone signed in chose to keep. Planning stays anonymous — nothing reaches this
 * table unless the person is signed in and asks for the plan to be saved.
 */
return new class extends Migration
{
    public function up(): void
    {
        Schema::create('saved_plans', function (Blueprint $table): void {
            $table->uuid('id')->primary();
            $table->foreignUuid('user_id')->constrained('users')->cascadeOnDelete();
            $table->string('title');
            // The plan as the client holds it: stops, order and times. Validated and clamped on
            // the way in, so this is our own shape rather than whatever was posted.
            $table->json('payload');
            $table->timestamps();
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('saved_plans');
    }
};
