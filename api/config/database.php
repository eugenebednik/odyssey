<?php

/*
 * Odyssey held no database at all until group trips arrived. It now stores exactly three
 * things — who signed in, the trips they host, and where each member of a trip is right now —
 * and nothing else. See App\Models for what each table may hold; the architecture test keeps
 * database access inside that namespace.
 *
 * Postgres in production (Fly hands us DATABASE_URL); SQLite in memory for the test suite, so
 * the suite stays fast and needs no server. Keep the schema and every query portable between
 * the two — no Postgres-only SQL — or the tests stop telling the truth about production.
 */

return [

    'default' => env('DB_CONNECTION', 'pgsql'),

    'connections' => [

        'pgsql' => [
            'driver' => 'pgsql',
            // Fly's Postgres attachment sets DATABASE_URL; the discrete variables are for
            // docker compose and anyone running Postgres by hand.
            'url' => env('DATABASE_URL'),
            'host' => env('DB_HOST', '127.0.0.1'),
            'port' => env('DB_PORT', '5432'),
            'database' => env('DB_DATABASE', 'odyssey'),
            'username' => env('DB_USERNAME', 'odyssey'),
            'password' => env('DB_PASSWORD', ''),
            'charset' => 'utf8',
            'prefix' => '',
            'prefix_indexes' => true,
            'search_path' => 'public',
            'sslmode' => env('DB_SSLMODE', 'prefer'),
        ],

        'sqlite' => [
            'driver' => 'sqlite',
            'url' => env('DATABASE_URL'),
            'database' => env('DB_DATABASE', database_path('odyssey.sqlite')),
            'prefix' => '',
            // Without this SQLite silently ignores foreign keys, and the cascade deletes are
            // how a trip's positions disappear with the trip. The tests must see them work.
            'foreign_key_constraints' => true,
        ],

    ],

    'migrations' => [
        'table' => 'migrations',
        'update_date_on_publish' => true,
    ],

];
