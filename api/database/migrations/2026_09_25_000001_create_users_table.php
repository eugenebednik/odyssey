<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\Schema;

/**
 * Who has signed in. There is no password column and there never should be: people sign in
 * through Apple or Google, we verify the identity token they bring, and we keep only what is
 * needed to recognise them again and show their name to the rest of a trip.
 */
return new class extends Migration
{
    public function up(): void
    {
        Schema::create('users', function (Blueprint $table): void {
            $table->uuid('id')->primary();
            // 'apple' or 'google', plus that provider's stable id for the person. The pair is
            // the identity: the same human signing in with both providers is two accounts, which
            // is the honest outcome when Apple may never tell us an email address.
            $table->string('provider', 16);
            $table->string('provider_subject');
            // Apple lets people hide their address behind a relay, or withhold it entirely.
            $table->string('email')->nullable();
            $table->string('display_name');
            $table->timestamp('last_seen_at')->nullable();
            $table->timestamps();

            $table->unique(['provider', 'provider_subject']);
        });
    }

    public function down(): void
    {
        Schema::dropIfExists('users');
    }
};
