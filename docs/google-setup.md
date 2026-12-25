# Getting real data: keys and credentials

Odyssey runs on mock data until you give it credentials. Each piece goes live on its own, so
you can do these one at a time. Everything goes into `.env` in the repo root (copy
`.env.example`), then `docker compose up -d`.

| What you get | Setting | Section |
|---|---|---|
| The real Google Map in the browser | `GOOGLE_MAPS_BROWSER_KEY` | 2 |
| Real venues, place names, travel times, weather | `GOOGLE_MAPS_API_KEY` and/or `GOOGLE_SERVICE_ACCOUNT_JSON` | 3 / 4 |
| The LLM agent (Claude Sonnet by default) | `ANTHROPIC_API_KEY` | 5 |

## 1. Google Cloud project (once)

1. Open <https://console.cloud.google.com>, sign in, **Select a project → New project**, name
   it `odyssey`, **Create**.
2. **Billing → Link a billing account** (Maps Platform requires one; there is a monthly free
   allowance per API).
3. **APIs & Services → Library** — search for and **Enable** each of:
   - Maps JavaScript API *(browser map)*
   - Places API (New) *(venues, hours, ratings)*
   - Geocoding API *(typed locations, place names)*
   - Routes API *(walking / driving times)*
   - Weather API *(weather tile)*
   - Maps SDK for iOS *(only for the iPhone app)*

## 2. Browser key — the map

1. **APIs & Services → Credentials → Create credentials → API key**. Rename it `odyssey-browser`.
2. **Application restrictions → Websites**: add `http://localhost:3000/*` (add your real
   domain later).
3. **API restrictions → Restrict key → Maps JavaScript API**. Save.
4. Put it in `.env` as `GOOGLE_MAPS_BROWSER_KEY=`.

This key is visible to anyone using the site — that is normal; the two restrictions are what
make it safe. A service account can **not** replace it: browsers can only use API keys.

## 3. Server key — data (simplest)

1. **Create credentials → API key**, rename it `odyssey-server`.
2. **API restrictions → Restrict key**: Places API (New), Geocoding API, Routes API, Weather API.
3. **Application restrictions**: None for local work; **IP addresses** (your server's egress
   IP) in production.
4. `.env`: `GOOGLE_MAPS_API_KEY=`. It only ever lives inside the API container.

## 4. Service account — data (optional, recommended for production)

Short-lived tokens instead of a long-lived key for Places, Routes and Weather. Geocoding has
no OAuth option, so keep the server key from step 3 but restrict it to **Geocoding API only**.

1. **IAM & Admin → Service accounts → Create service account**. Name `odyssey-api`. **Create
   and continue**.
2. **Grant this service account access → Role: Service Usage Consumer**
   (`roles/serviceusage.serviceUsageConsumer`). Done. No other role is needed.
3. Open the account → **Keys → Add key → Create new key → JSON**. A file downloads — treat it
   like a password and never commit it.
   *(If your organisation blocks key creation, the policy
   `iam.disableServiceAccountKeyCreation` must be lifted by an org admin.)*
4. Encode it onto one line and put it in `.env`:
   ```sh
   base64 -i ~/Downloads/odyssey-*.json | tr -d '\n'
   ```
   `GOOGLE_SERVICE_ACCOUNT_JSON=<that output>`
5. Leave `GOOGLE_AUTH=auto`: the service account is used wherever Google allows it, the key
   elsewhere. `api_key` or `service_account` force one or the other.

With only a service account and no server key, everything works except place *names*
(typed locations use the built-in city list and device fixes show coordinates).
On AWS, put the JSON in Secrets Manager / SSM and inject it as the same env variable.

## 5. LLM key — the agent

**Claude (default).** <https://console.anthropic.com> → **Settings → Billing** (add credit) →
**API keys → Create key**. `.env`: `ANTHROPIC_API_KEY=`. Defaults: `ANTHROPIC_MODEL=claude-sonnet-5-6`,
`ANTHROPIC_EFFORT=medium` (try `low` if searches feel slow).

**OpenAI instead** (`LLM_PROVIDER=openai`):


1. <https://platform.openai.com> → sign in → **Settings → Billing**: add a payment method and
   a little credit; set a monthly **usage limit**.
2. **API keys → Create new secret key**, name `odyssey`, permissions *Restricted → Model
   capabilities (Responses): Write* is enough. Copy it now — it is shown once.
3. `.env`: `OPENAI_API_KEY=`. Defaults are `OPENAI_MODEL=gpt-5.5`,
   `OPENAI_REASONING_EFFORT=medium` (try `low` if searches feel slow).

Gemini instead: <https://aistudio.google.com> → **Get API key**, then `LLM_PROVIDER=gemini`
and `GEMINI_API_KEY=`.

## 6. Apply and check

```sh
docker compose up -d
docker compose logs api | tail        # boot errors name the missing key, if any
```

Run a search in the app, then look at the response's `meta.providers` in the browser's network
tab: `{"llm":"claude","places":"google"}` means you are fully live (`heuristic` / `mock` mean
that part is still on stand-ins). Finally set a **budget alert** under Google Cloud → Billing →
Budgets & alerts.
