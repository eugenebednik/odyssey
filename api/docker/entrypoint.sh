#!/bin/sh
# FrankenPHP, started by Laravel Octane, answers HTTP and keeps the application booted in its workers.
# Beside it runs `trips:watch`, which erases old positions.
set -e

if [ -z "$APP_KEY" ]; then
    if [ "$APP_ENV" = "production" ]; then
        echo "APP_KEY is required: session tokens are signed with a secret derived from it." >&2
        exit 1
    fi
    APP_KEY="base64:$(head -c 32 /dev/urandom | base64)"
    export APP_KEY
    echo "No APP_KEY given — generated an ephemeral one (tokens reset on restart)." >&2
fi

php artisan package:discover --ansi >/dev/null
php artisan config:cache >/dev/null
php artisan route:cache >/dev/null

# Bring the schema up to date before serving. A failure here must not stop the app starting:
# searching and planning never touch a database, and serving those beats serving nothing.
if [ -n "$DATABASE_URL" ] || [ -n "$DB_HOST" ]; then
    if php artisan migrate --force --no-interaction; then
        echo "odyssey: schema is up to date" >&2
        # Beside the server: erases the positions nobody is shown any more, every minute, and keeps the
        # machine awake until the last one is gone. It ends once a day, or when something is wrong with
        # it, and is started again.
        (while :; do php artisan trips:watch >/dev/null || true; sleep 10; done) &
    else
        echo "odyssey: MIGRATIONS FAILED — starting anyway; group trips and accounts will not work" >&2
    fi
fi

# One worker serves one request at a time, and most requests here spend their time waiting on
# a language model or on Google, so the number of workers is the number of requests the API
# can have in flight.
#
# A worker is restarted after OCTANE_MAX_REQUESTS requests, which bounds whatever memory a
# long-lived process might hold on to.
exec php artisan octane:frankenphp \
    --host=0.0.0.0 \
    --port=8080 \
    --admin-host=127.0.0.1 \
    --admin-port=2019 \
    --workers="${OCTANE_WORKERS:-8}" \
    --max-requests="${OCTANE_MAX_REQUESTS:-500}" \
    --caddyfile=/etc/frankenphp/Caddyfile \
    --log-level="${OCTANE_LOG_LEVEL:-warn}"
