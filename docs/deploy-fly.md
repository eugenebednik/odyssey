# Deploying Odyssey to Fly.io

Two apps and a managed Redis. The API is Laravel Octane on FrankenPHP, one process in one
machine (the `runtime` target of `api/Dockerfile`), and the web app is the Nuxt image; both are
the images `docker compose` uses. Both get HTTPS and a `*.fly.dev` hostname for free,
and both suspend when idle, so a test deployment costs close to nothing.

| App | Hostname | Image |
|---|---|---|
| `odyssey-planner-api` | `https://odyssey-planner-api.fly.dev` | `api/Dockerfile`, target `runtime` |
| `odyssey-web` | `https://odyssey.eugenebednik.com` (also `https://odyssey-web.fly.dev`) | `web/Dockerfile`, default target |

## 1. Sign in and create the apps

```sh
flyctl auth login                      # opens a browser
flyctl apps create odyssey-planner-api
flyctl apps create odyssey-web
```

## 2. Redis

```sh
flyctl redis create --name odyssey-cache            # Upstash, pick the same region
flyctl redis status odyssey-cache                   # copy the connection URL
```

The URL looks like `redis://default:…@fly-odyssey-cache.upstash.io:6379`. Laravel reads it from
`REDIS_URL`. Use the `rediss://` form if you enable TLS.

## 3. API secrets

Nothing secret belongs in `fly/api.toml` — it is committed. Set these once:

```sh
cd /path/to/plain-travel

flyctl secrets set -a odyssey-planner-api \
  APP_KEY="base64:$(openssl rand -base64 32)" \
  ODYSSEY_SESSION_SECRET="$(openssl rand -base64 48)" \
  REDIS_URL='<from step 2>' \
  CORS_ALLOWED_ORIGINS='https://odyssey.eugenebednik.com,https://odyssey-web.fly.dev' \
  GOOGLE_MAPS_API_KEY='<server key>' \
  ANTHROPIC_API_KEY='<claude key>'
```

`APP_KEY` must stay fixed: session tokens are signed with a secret derived from it, so changing
it logs everyone out. Add `ANTHROPIC_WORKSPACE_ID` as well if your key is organisation-level
rather than workspace-scoped.

## 3b. Postgres

Group trips and accounts need a database. Anonymous planning still does not.

```sh
flyctl postgres create --name odyssey-db          # pick the same region
flyctl postgres attach odyssey-db -a odyssey-planner-api
```

Attaching sets `DATABASE_URL` on the API, which `config/database.php` prefers over the discrete
`DB_*` variables. Migrations run on boot from the container entrypoint, so the first deploy
after this creates the schema by itself.

Nobody is shown a position once its trip is over, or once it is five minutes old: the API sees to that in
every answer. The rows themselves are cleared by `trips:prune` (positions nobody is shown any more, and
trips 30 days after their last day) and `plans:prune-shared` (plan links after 30 days). Three things run them:

- **Every minute, beside the server.** The entrypoint starts `trips:watch` once the schema is up to date. It runs
  both, and while anybody's position is still stored it asks for the API's own `/healthz` by its public address
  (`ODYSSEY_OWN_ADDRESS` in `fly/api.toml`), every 20 seconds. Fly puts a machine to sleep only when nobody asks
  it for anything, so it stays awake until the last position is erased, some five minutes after the last one was
  sent. Without the address it asks nobody. When the database does not answer it stops asking after five minutes.

- **Every request.** `PruneExpiredTrips` is a terminable middleware: after an answer has gone out it runs
  both, at most once a minute, behind an atomic cache lock so two machines cannot both start. The API scales
  to zero, so `schedule:work` would mean paying for a machine to stay awake purely to run two commands. While
  it is awake, Fly's own health check (every 30 seconds) is enough.
- **Every hour, a request from GitHub.** An API nobody calls sleeps, and erases nothing: when a trip ends in
  the night and the watcher has failed, its last positions would lie there until somebody uses Odyssey again.
  `.github/workflows/wake-for-cleanup.yml` asks for `/healthz` once an hour, which wakes the machine for a few
  minutes. It needs no secret, costs nothing at GitHub while the repository is public, and can be started by
  hand (Actions, Wake for clean-up, Run workflow). It works once it is on `main`.

The first is what erases positions within minutes, and the other two are there for when it fails. For that case the
privacy policy says "a few hours later at most" and not "within the hour", because of what can go wrong then:

- GitHub starts scheduled runs late when it is busy, and leaves some out. The next one makes up for it.
- **After 60 days without any activity in the repository, GitHub switches the schedule off.** It emails first.
  Turn it on again under Actions, Wake for clean-up, Enable workflow; until then only visitors wake the API.
- When the API does not answer, the run fails and GitHub emails whoever last changed the workflow's `cron` line.
- The address is written out in the workflow. A test in `api/` fails when it is not the app in `fly/api.toml`.

Sign-in needs its own configuration: see `docs/sign-in-setup.md`.

## 4. Deploy

```sh
flyctl deploy ./api -c "$PWD/fly/api.toml"
curl https://odyssey-planner-api.fly.dev/healthz          # {"status":"ok"}

flyctl secrets set -a odyssey-web \
  NUXT_PUBLIC_API_BASE='https://odyssey-planner-api.fly.dev' \
  NUXT_PUBLIC_GOOGLE_MAPS_KEY='<browser key>'

flyctl deploy ./web -c "$PWD/fly/web.toml"
```

The commands above are for the first deploy, and they build the images on Fly.io. After that
the pipeline deploys: see the next section.

## 4b. Deploys from GitHub

Every merge to `main` that passes CI is released (a version tag, a GitHub release, the `api` and
`web` images on GHCR), and `.github/workflows/deploy.yml` then puts those images on the two
apps: the API first, then the web app. It needs three things in the repository, set once:

```sh
# one deploy token per app; each can change that app and nothing else in the account
flyctl tokens create deploy -a odyssey-planner-api | gh secret set FLY_API_TOKEN_API
flyctl tokens create deploy -a odyssey-web         | gh secret set FLY_API_TOKEN_WEB
gh variable set DEPLOY_ENABLED --body true          # the switch for deploying by itself
```

To roll back, or to deploy by hand: Actions, Deploy, Run workflow, and give a released version
(`1.4.2`, without the `v`). It takes the Fly.io settings from that version's tag, so an older
version comes back with the settings it shipped with. Secrets set with `flyctl secrets set` are
not part of a version and stay as they are.

## 5. Re-restrict the Google browser key

**The map will be blank until you do this.** The browser key is restricted to
`http://localhost:3000/*`; in the Cloud console add:

```
https://odyssey.eugenebednik.com/*
https://odyssey-web.fly.dev/*
```

Leave the server key unrestricted by IP, or add the app's outbound addresses from
`flyctl ips list -a odyssey-planner-api` — Fly's egress addresses can change, so an IP restriction there
needs revisiting.

## 6. Point the iPhone app at it

In `ios/Config.xcconfig` (gitignored), note that `//` starts a comment in xcconfig files:

```
API_BASE_URL = https:/$()/odyssey-planner-api.fly.dev
```

With HTTPS there is no App Transport Security exception to make, so this works on a physical
device with no further changes. Rebuild and run from Xcode.

## Checks and upkeep

```sh
flyctl logs -a odyssey-planner-api
flyctl status -a odyssey-planner-api
flyctl ssh console -a odyssey-planner-api
```

- A search that returns `"providers":{"llm":"claude","places":"google"}` means everything is live;
  `heuristic` or `mock` means a key is missing or out of credit.
- `ODYSSEY_PROVIDER_MODE=live` is set, so the API refuses to start on mock data in production
  rather than quietly serving invented venues.
- `TRUSTED_PROXIES=*` is set because Fly terminates TLS at its edge; without it every request
  would appear to come from the same address and the per-IP rate limits would be meaningless.
- Both apps scale to zero. The first request after an idle period pays a cold start of a second
  or two.
