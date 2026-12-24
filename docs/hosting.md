# Hosting: where Odyssey runs, and when that should change

Written 2026-10-05, against what is actually deployed.

## What is running now

| | |
|---|---|
| `odyssey-planner-api` | 1 machine, shared CPU, 512 MB, `yyz`, scales to zero |
| `odyssey-web` | 1 machine, `yyz`, scales to zero |
| `odyssey-planner-db` | 1 machine, `postgres-flex`, 1 GB volume, `yyz` |
| Backups | automatic volume snapshots, **daily, 30-day retention**, restore tested 2026-10-05 |

## Is Fly capable of scaling this?

For this workload, yes — and the hard part is already done.

The API is **stateless**: sessions are signed tokens, there is no server-side session store and
no sticky routing. That is what makes horizontal scaling a matter of raising a number, and it is
usually the expensive thing to retrofit. `flyctl scale count 4 --region yyz,ams,syd` is the whole
exercise. Fly also puts machines near people, which suits an app whose users are, by definition,
somewhere specific.

A PHP API serving JSON in front of Postgres is not a demanding shape. Odyssey would hit limits
imposed by **Google Places pricing** long before it hit limits imposed by Fly — Places is already
86% of the per-user cost, and that bill is identical on any cloud.

So the honest answer to "is Fly capable" is: for anything short of serious scale, the platform is
not the constraint, and moving to AWS would not make Odyssey faster or cheaper today.

## The thing that actually deserves attention

Not scale — **durability**.

The database is a single `postgres-flex` machine. Fly says this plainly, every time you touch it:
unmanaged Postgres is unsupported, and operations, management and disaster recovery are yours.
Concretely, today:

- **One node.** No failover. If that machine or its volume is lost, Odyssey's accounts and trips
  are lost with it until someone restores by hand.
- **Snapshots were daily with 5 days of retention** — a recovery point of up to 24 hours and a
  window thinner than most people would want. Now 30 days.
- **The restore had never been tested.** An untested backup is a belief, not a backup. It has
  been tested now; see below.

### What has been done (2026-10-05)

- **The restore is tested.** A `pg_dump` was restored into a scratch database on the same server
  and compared against live: identical row counts, identical trip codes and expiry dates, and all
  three stored positions intact. The scratch copy was then dropped. This is the step that turns a
  backup from a belief into a fact, and it had never been done.
- **Snapshot retention raised from 5 days to 30**, scheduled snapshots confirmed on.
- **`scripts/backup-db.sh`** takes a logical backup off the machine on demand. The dump is written
  on the server, streamed back over SSH and deleted there, so it never lingers on the server's
  disk. `backups/` and `*.dump` are gitignored — the dump holds email addresses, trip names and
  members' last positions, and belongs nowhere near the repository.

### What is still open

Still a **single node**: no failover. And the snapshots, however long they are kept, live with
that one volume — they survive a bad migration, not the loss of the app. Closing that means one
of:

1. **Fly Managed Postgres** (`fly mpg create`) — supported by Fly, with managed backups and
   point-in-time recovery, on Basic/Starter/Launch/Scale/Performance plans. Attaching is the same
   detach/attach we did to move regions, plus a dump and restore. This is the recommendation: it
   retires the whole class of problem rather than managing it.
2. **Or stay on flex** and add a replica (`fly machines clone`) for failover, plus a scheduled
   run of `scripts/backup-db.sh` to somewhere off Fly.

Either way, do it before any cloud migration. A migration carries its own risk, and carrying an
untested backup into one compounds two risks instead of retiring one.

## How live is "live" (measured 2026-10-05)

Positions are polled, not pushed. Every client sends its own position every five seconds and
asks for everyone else's every five seconds (`PING_INTERVAL_MS` / `REFRESH_INTERVAL_MS` on web,
`TripTiming` on iOS). Measured against production:

- A position is **written in ~0.3s and readable by another member ~0.3s later** — nothing is
  cached on the way, so the server adds no delay worth naming.
- End to end, a pin is therefore **between about half a second and ten seconds old**: up to five
  waiting for the mover's phone to send, up to five waiting for your app to ask. Typically ~5s.
- A trip of **twelve members pinging every five seconds ran for twenty minutes with nothing
  dropped**, which is ~2.4 requests a second on one shared-cpu-1x machine.

What is *not* comfortable is a dozen requests arriving in the same instant: on the `shared-cpu-1x`
machine, 8 of 12 simultaneous requests came back in 0.3s and the rest took 13 seconds. Real
clients are not synchronised, so this is a burst nobody sends in practice — but it is the first
thing to buy out of if the trip sizes grow, by moving to `shared-cpu-2x`.

Push (WebSockets or SSE) would cut the five seconds, and does not fit this shape: a persistent
connection per member against eight Octane workers, on a machine that is meant to scale to
zero, trades a cheap, stateless API for an expensive one. Halving the traffic is the cheaper
win if it is ever needed — the position write could return the roster, making the separate
refresh unnecessary.

## When AWS becomes the right answer

Triggers, not vibes. Any one of these is a real reason; none of them is true today:

- **Compliance** — SOC 2, HIPAA, or a customer contract that names AWS or demands data residency
  Fly cannot evidence.
- **Managed breadth** — you want RDS with multi-AZ failover and PITR, ElastiCache, SQS, Athena,
  and would rather buy them than run them.
- **The team already runs AWS** — one place to look, one IAM story, one bill. This is a better
  reason than it sounds.
- **Sustained, predictable load** where reserved or savings-plan pricing beats Fly's per-second
  billing. Scale-to-zero is cheaper until it isn't.
- **Enterprise buyers** who ask where it runs and do not accept the answer.

What is *not* a reason: "AWS scales better." At Odyssey's shape, both scale further than the
Google Places budget does.

## The migration, when it is warranted

Odyssey is deliberately portable, which is why this is a plan and not a rewrite. The API is a
Docker image driven by environment variables, talks to Postgres, and uses no Fly-specific API.

| Piece | Fly today | AWS |
|---|---|---|
| API | machine running Laravel Octane on FrankenPHP | **ECS Fargate** behind an ALB, or **App Runner** for less to operate |
| Database | postgres-flex, 1 node | **RDS Postgres**, multi-AZ, PITR |
| Cache | file (scale-to-zero made Redis pointless) | **ElastiCache** — the code already reads `REDIS_URL` |
| Web | Nitro server on a machine | same image on Fargate, or prerender and serve from **S3 + CloudFront** |
| Secrets | `flyctl secrets` | **Secrets Manager** or SSM Parameter Store |
| TLS / DNS | Fly certs | **ACM + Route 53** |
| Scheduled prune | terminable middleware, and a request from GitHub every hour (see below) | **EventBridge → ECS task** running `trips:prune` |

### Steps

1. **Harden the database first**, as above. Do not migrate an untested backup.
2. **Infrastructure as code** — Terraform or CDK. Doing this click-by-click in the console is how
   you end up unable to rebuild it.
3. **Stand up RDS** and restore a dump into it. Confirm `php artisan migrate:status` is clean.
4. **Push the image to ECR**, run the API task against RDS, exercise the flow end to end on the
   ALB's own hostname before any DNS changes.
5. **Move the web app**, pointing `NUXT_PUBLIC_API_BASE` at the new API.
6. **Cut over.** Odyssey has no long-lived connections and no in-flight state, so a short
   maintenance window is enough: stop writes on Fly, final `pg_dump` → restore, flip DNS, watch.
   Lower the DNS TTL a day in advance.
7. **Keep Fly running for a week.** Rolling back is flipping DNS back, as long as you have not
   taken it down.

### What changes in the code

Very little, which is the point:

- `ODYSSEY_WEB_URL`, `CORS_ALLOWED_ORIGINS`, `API_BASE_URL` (iOS), and the Google OAuth
  **authorised origins and redirect URIs** all name the host. The last one is easy to forget and
  fails as an opaque `redirect_uri_mismatch`.
- `TRUSTED_PROXIES` is `*` because Fly terminates TLS at its edge. Behind an ALB it should name
  the VPC CIDR instead — `*` behind a load balancer that does not strip the header lets a caller
  forge their own IP and walk through the per-IP rate limits.
- `PruneExpiredTrips` exists because the API scales to zero and a scheduler had nowhere to live.
  On AWS, run `trips:prune` and `plans:prune-shared` from EventBridge and the middleware becomes
  a belt to the braces —
  harmless either way, since it runs once a minute at most and behind a lock. The hourly request
  (`.github/workflows/wake-for-cleanup.yml`) can go then.
- `docs/deploy-fly.md` stops being true. Replace it rather than leaving it to mislead.

### Rough cost

Fly today is a few dollars a month, mostly because everything sleeps. A conservative AWS
equivalent — one small Fargate task per service plus `db.t4g.micro` multi-AZ — lands nearer
$70–110/month before traffic, and does not sleep. That buys managed failover and backups, not
speed.

## Recommendation

**Stay on Fly. Fix the database this week.** Managed Postgres or a replica plus a tested restore
closes the only risk that can actually lose something people care about.

Revisit AWS when one of the triggers above is true. Keep the app portable in the meantime — no
Fly-specific APIs, everything through environment variables — which costs nothing and is what
makes this a weekend's work rather than a project when the day comes.
