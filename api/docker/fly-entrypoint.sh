#!/bin/sh
# Fly gives each app one container, so nginx and php-fpm share this one: php-fpm goes to the
# background on a loopback socket, nginx stays in the foreground as the process Fly supervises.
set -e

: "${PHP_FPM_UPSTREAM:=127.0.0.1:9000}"
export PHP_FPM_UPSTREAM

if [ -z "$APP_KEY" ]; then
    echo "APP_KEY is required: session tokens are signed with a secret derived from it." >&2
    exit 1
fi

envsubst '${PHP_FPM_UPSTREAM}' < /etc/nginx/templates/default.conf.template > /etc/nginx/http.d/default.conf

php artisan package:discover --ansi >/dev/null
php artisan config:cache >/dev/null
php artisan route:cache >/dev/null

# Bring the schema up to date before serving. Group trips need a database; without this a fresh
# machine would answer every trip request with a missing-table error.
if [ -n "$DATABASE_URL" ] || [ -n "$DB_HOST" ]; then
    php artisan migrate --force --no-interaction
fi

php-fpm --daemonize

# Wait for the socket rather than sleeping blindly, so nginx never starts against a dead pool.
i=0
until php -r 'exit(@fsockopen("127.0.0.1", 9000) ? 0 : 1);' 2>/dev/null; do
    i=$((i + 1))
    [ "$i" -gt 50 ] && echo "php-fpm did not come up" >&2 && exit 1
done

exec nginx -g 'daemon off;'
