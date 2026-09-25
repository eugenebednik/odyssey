#!/bin/sh
set -e

# Local convenience only: production must be given a stable APP_KEY, because
# session tokens are signed with a secret derived from it.
if [ -z "$APP_KEY" ]; then
    if [ "$APP_ENV" = "production" ]; then
        echo "APP_KEY is required in production." >&2
        exit 1
    fi
    APP_KEY="base64:$(head -c 32 /dev/urandom | base64)"
    export APP_KEY
    echo "No APP_KEY given — generated an ephemeral one (tokens reset on restart)." >&2
fi

php artisan package:discover --ansi >/dev/null
php artisan config:cache >/dev/null
php artisan route:cache >/dev/null

# Group trips need a schema. Postgres is healthy before this container starts (compose waits on
# its healthcheck), so a failure here is a real problem rather than a race.
if [ -n "$DATABASE_URL" ] || [ -n "$DB_HOST" ]; then
    php artisan migrate --force --no-interaction
fi

exec "$@"
