# syntax=docker/dockerfile:1
#
# Targets:
#   runtime — Laravel Octane on FrankenPHP: one process that answers HTTP on :8080 and keeps
#             the application booted in its workers
#   test    — dev dependencies + Pest: `docker compose run --rm api-test`

# ---- PHP base ------------------------------------------------------------------
# FrankenPHP is Caddy with PHP built in. Debian rather than Alpine: FrankenPHP recommends its
# Debian images (the Alpine ones use musl libc and have known issues with it).
FROM dunglas/frankenphp:1.14.1-php8.6-trixie AS base
# pdo_pgsql: without it the app has PDO but no way to reach Postgres, and every group-trip
# request fails at the connection. pcntl: Octane's signal handling. mbstring: no longer built
# into the PHP image from 8.6, and Laravel cannot start without it.
# OPcache is part of PHP itself from 8.5; its php.ini settings still apply.
RUN install-php-extensions pcntl pdo_pgsql mbstring
WORKDIR /app

# ---- Production dependencies -----------------------------------------------------
FROM composer:2 AS vendor
WORKDIR /app
COPY composer.json composer.lock ./
RUN composer install --no-dev --no-scripts --no-autoloader --prefer-dist --no-interaction --no-progress --ignore-platform-reqs
COPY . .
RUN composer dump-autoload --optimize --classmap-authoritative --no-dev --no-scripts

# ---- Test image --------------------------------------------------------------------
FROM base AS test
# Composer unpacks its downloads with unzip.
RUN apt-get update && apt-get install -y --no-install-recommends unzip && rm -rf /var/lib/apt/lists/*
COPY --from=composer:2 /usr/bin/composer /usr/bin/composer
COPY composer.json composer.lock ./
RUN composer install --no-scripts --no-autoloader --prefer-dist --no-interaction --no-progress
COPY . .
RUN cp .env.example .env \
    && composer dump-autoload --optimize --no-scripts \
    && php artisan package:discover --ansi
CMD ["./vendor/bin/pest", "--colors=always"]

# ---- Runtime: Laravel Octane on FrankenPHP -----------------------------------------------
# The application is loaded once per worker and stays in memory, where php-fpm loaded it again
# for every request, and a worker keeps its database and HTTPS connections between requests.
FROM base AS runtime
ENV APP_ENV=production \
    APP_DEBUG=false \
    LOG_CHANNEL=stderr \
    OCTANE_SERVER=frankenphp \
    OCTANE_WORKERS=8

RUN cp "$PHP_INI_DIR/php.ini-production" "$PHP_INI_DIR/php.ini"
COPY docker/php.ini "$PHP_INI_DIR/conf.d/zz-odyssey.ini"
COPY docker/Caddyfile /etc/frankenphp/Caddyfile
COPY docker/entrypoint.sh /usr/local/bin/odyssey-entrypoint
COPY --from=vendor /app /app

# The server listens on 8080 as an ordinary user, so the binary needs no capability to bind a
# low port; Caddy keeps its own state under /data and /config.
RUN chmod +x /usr/local/bin/odyssey-entrypoint \
    && rm -rf /app/tests /app/docker /app/.env* \
    && setcap -r /usr/local/bin/frankenphp \
    && chown -R www-data:www-data /app/storage /app/bootstrap/cache /data/caddy /config/caddy
USER www-data

EXPOSE 8080
# The app's own check, asked over HTTP as a client would.
HEALTHCHECK --interval=15s --timeout=3s --start-period=25s --retries=3 \
    CMD php -r 'exit(@file_get_contents("http://127.0.0.1:8080/healthz") === false ? 1 : 0);'

ENTRYPOINT ["odyssey-entrypoint"]
CMD []
