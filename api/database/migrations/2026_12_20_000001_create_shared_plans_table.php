<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

/**
 * A day plan someone sent as a link. Nothing reaches this table until the person presses Share,
 * and nothing in it identifies them: no account, no starting point, no route geometry. It is
 * deleted 30 days after it is made (`plans:prune-shared`).
 */
return new class extends Migration
{
    public function up(): void
    {
        Schema::create('shared_plans', function (Blueprint $table): void {
            // The slug in /p/{id}: unguessable, because the link is the only key.
            $table->string('id', 10)->primary();
            $table->string('title', 80);
            // Rebuilt field by field on the way in (SharedPlanService::clean), so this is our
            // own shape rather than whatever was posted.
            $table->json('payload');
            $table->timestamp('expires_at')->index();
            $table->timestamps();
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('shared_plans');
    }
};
