# syntax=docker/dockerfile:1

# ---- deps: full install (dev deps are needed to build and to test) ----------------------
FROM node:26-alpine AS deps
WORKDIR /app
COPY package.json package-lock.json ./
# postinstall runs `nuxt prepare`, which needs the sources — run it in the next stage instead.
RUN npm ci --ignore-scripts

# ---- source: deps + code + generated Nuxt types -----------------------------------------
FROM deps AS source
COPY . .
RUN npx nuxt prepare

# ---- test: `docker compose --profile test run --rm web-test` -----------------------------
FROM source AS test
ENV CI=true
CMD ["npm", "test"]

# ---- build ------------------------------------------------------------------------------
FROM source AS build
RUN npm run build

# ---- runtime (default target): self-contained Nitro server, no node_modules, non-root ---
FROM node:26-alpine AS runtime
ENV NODE_ENV=production HOST=0.0.0.0 PORT=3000
WORKDIR /app
COPY --from=build --chown=node:node /app/.output ./.output
USER node
EXPOSE 3000
# NUXT_PUBLIC_API_BASE / NUXT_PUBLIC_GOOGLE_MAPS_KEY / NUXT_PUBLIC_GOOGLE_MAPS_MAP_ID are read
# at container start (Nitro injects them into the page per request) — nothing is baked in.
HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -qO /dev/null http://127.0.0.1:3000/ || exit 1
CMD ["node", ".output/server/index.mjs"]
