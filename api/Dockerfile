# syntax=docker/dockerfile:1
#
# Targets:
#   runtime — php-fpm serving the Laravel app on :9000 (FastCGI)
#   nginx   — unprivileged Nginx on :8080 in front of it
#   test    — dev dependencies + Pest: `docker compose run --rm api-test`

# ---- PHP base ------------------------------------------------------------------
FROM php:8.6-fpm-alpine AS base
# libpq is the Postgres client library; its headers are only needed to build pdo_pgsql, so they
# are removed again rather than shipped. Without this extension the app has PDO but no way to
# reach Postgres, and every group-trip request fails at the connection.
# mbstring is no longer built into the official image from PHP 8.6, and Laravel cannot start
# without it; oniguruma is the regex library it links against.
# OPcache is part of PHP itself from 8.5 (no longer a separate extension to install); its php.ini settings still apply.
RUN apk add --no-cache fcgi libpq oniguruma \
    && apk add --no-cache --virtual .build-deps postgresql-dev oniguruma-dev \
    && docker-php-ext-install pdo_pgsql mbstring \
    && apk del .build-deps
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
COPY --from=composer:2 /usr/bin/composer /usr/bin/composer
COPY composer.json composer.lock ./
RUN composer install --no-scripts --no-autoloader --prefer-dist --no-interaction --no-progress
COPY . .
RUN cp .env.example .env \
    && composer dump-autoload --optimize --no-scripts \
    && php artisan package:discover --ansi
CMD ["./vendor/bin/pest", "--colors=always"]

# ---- Runtime: php-fpm ----------------------------------------------------------------
FROM base AS runtime
ENV APP_ENV=production \
    APP_DEBUG=false \
    LOG_CHANNEL=stderr \
    PHP_FPM_MAX_CHILDREN=20

RUN cp "$PHP_INI_DIR/php.ini-production" "$PHP_INI_DIR/php.ini"
COPY docker/php.ini "$PHP_INI_DIR/conf.d/zz-odyssey.ini"
COPY docker/php-fpm.conf /usr/local/etc/php-fpm.d/zz-odyssey.conf
COPY docker/entrypoint.sh /usr/local/bin/odyssey-entrypoint
COPY docker/healthcheck.sh /usr/local/bin/odyssey-healthcheck
COPY --from=vendor /app /app

RUN chmod +x /usr/local/bin/odyssey-entrypoint /usr/local/bin/odyssey-healthcheck \
    && rm -rf /app/tests /app/docker /app/.env* \
    && chown -R www-data:www-data /app/storage /app/bootstrap/cache
USER www-data

EXPOSE 9000
HEALTHCHECK --interval=15s --timeout=3s --start-period=20s --retries=3 CMD ["odyssey-healthcheck"]

ENTRYPOINT ["odyssey-entrypoint"]
CMD ["php-fpm"]

# ---- Nginx ---------------------------------------------------------------------------------
FROM nginxinc/nginx-unprivileged:1.31-alpine AS nginx
COPY docker/nginx/default.conf.template /etc/nginx/templates/default.conf.template
# Where php-fpm lives: "api:9000" in compose, "127.0.0.1:9000" in a shared task/pod.
ENV PHP_FPM_UPSTREAM=api:9000
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s --start-period=10s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8080/nginx-health || exit 1

# ---- Fly.io: nginx + php-fpm in one container ------------------------------------------------
# Fly runs a single image per app, so the two processes that compose splits into separate
# services live together here. Same nginx config, same php-fpm pool, same app code.
FROM runtime AS fly
USER root
RUN apk add --no-cache nginx gettext \
    # nginx opens its compiled-in log path before it ever reads our config, so that
    # directory has to exist and be writable even though the logs go to stderr.
    && mkdir -p /etc/nginx/templates /etc/nginx/http.d /var/lib/nginx/tmp /var/log/nginx /run/nginx \
    && chown -R www-data:www-data /var/lib/nginx /var/log/nginx /run/nginx /etc/nginx/http.d
COPY docker/nginx/default.conf.template /etc/nginx/templates/default.conf.template
COPY docker/nginx/nginx.conf /etc/nginx/nginx.conf
COPY docker/fly-entrypoint.sh /usr/local/bin/odyssey-fly
RUN chmod +x /usr/local/bin/odyssey-fly
USER www-data
ENV PHP_FPM_UPSTREAM=127.0.0.1:9000
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s --start-period=25s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8080/healthz || exit 1
ENTRYPOINT ["odyssey-fly"]
CMD []
