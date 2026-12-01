# UPI Guard — Payment Platform with Explainable Fraud Detection

[![CI](https://github.com/1005Manasvi/upi_guard/actions/workflows/ci.yml/badge.svg)](https://github.com/1005Manasvi/upi_guard/actions/workflows/ci.yml)

A UPI-style payment platform: users get a wallet and a UPI ID and send money to each other. Every transaction is scored by a fraud service that explains its decision, a transaction graph finds money-mule rings, and flagged cases go to a human review queue.

**[▶ Watch the 30-second walkthrough](docs/walkthrough.webm)** (recorded automatically by Playwright on the full Docker stack)

| A scam-like payment is blocked; the payer is told nothing more | The reviewer sees why (SHAP reasons) |
|---|---|
| ![Blocked payment](docs/screenshots/02-payment-blocked.png) | ![Case with SHAP reasons](docs/screenshots/04-case-shap-reasons.png) |
| **The review queue, most urgent first** | **A mule ring found by the graph scan** |
| ![Review queue](docs/screenshots/03-review-queue.png) | ![Mule ring](docs/screenshots/05-mule-ring.png) |

Screenshots and video are made by `e2e/capture/` against a stack seeded with `scripts/demo.py`; re-run it to refresh them.

## Build phases

| Phase | What gets built | Status |
|---|---|---|
| 1 | Payment backend (Spring Boot + PostgreSQL): register/login (JWT), wallets, UPI IDs, safe transfers, duplicate-payment protection, history | ✅ Done |
| 2 | Fraud service (Python FastAPI): transaction features, XGBoost model, SHAP explanations; backend scores every transfer | ✅ Done |
| 3 | Mule-ring detection on the transaction graph + LLM-written investigation report + admin review queue | ✅ Done |
| 4 | React frontend: user app (pay, history) and admin dashboard (flagged cases) | ✅ Done |
| 5 | Rate limiting and account lockout, Docker Compose for everything, production deploy config (Caddy + HTTPS), browser end-to-end tests, measured metrics, screenshots and walkthrough video | ✅ Done |

## Run everything with Docker (quickest)

```powershell
Copy-Item .env.example .env   # then fill in JWT_SECRET and ADMIN_PASSWORD (instructions inside)
docker compose up -d --build
```

If the build stops with `additional privileges requested: pass "--allow=fs.read=..."` (Docker Compose v5 on Windows), turn off Compose's bake builder for that terminal with `$env:COMPOSE_BAKE = "false"` and run the command again.

Open http://localhost:3000. Compose starts PostgreSQL, the fraud service, the backend and nginx (serving the React app and forwarding `/api`), in dependency order using health checks. Only nginx is published, on localhost; the other services talk over the private compose network.

## Deploy to a server

Deployment-ready, not currently hosted. To host it yourself:

On any Linux VM with Docker and a domain whose DNS points at it, set `DOMAIN` in `.env` and run:

```bash
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

The overlay adds Caddy as the only public entry point (ports 80/443, automatic Let's Encrypt HTTPS, HSTS) and removes the localhost port bindings. Request path: browser → Caddy → nginx → payment-service → fraud-service / PostgreSQL. Don't publish nginx directly to the internet without Caddy in front: the per-IP rate limits rely on the client IP that Caddy sets.

## Run from source (Windows PowerShell)

```powershell
# 1. Start PostgreSQL (only reachable from this laptop)
docker compose up -d postgres

# 2. Set a JWT signing secret (random, at least 32 characters)
$b = New-Object byte[] 48; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
$env:JWT_SECRET = [Convert]::ToBase64String($b)

# 3. Start the fraud service on http://localhost:8000 (first time: create the venv)
cd fraud-service
py -3.12 -m venv .venv; .venv\Scripts\pip install -r requirements-dev.txt
.venv\Scripts\python -m uvicorn app.main:app --host 127.0.0.1 --port 8000

# Optional: let Claude write investigation reports (without a key, a plain template report is used)
$env:ANTHROPIC_API_KEY = "sk-ant-..."

# 4. In a second terminal (set JWT_SECRET there too), run the backend on http://localhost:8080.
#    ADMIN_EMAIL / ADMIN_PASSWORD (12+ characters) create the admin account on first start.
cd payment-service
$env:ADMIN_EMAIL = "admin@upiguard.local"; $env:ADMIN_PASSWORD = "choose-a-long-password"
mvn spring-boot:run
```

```powershell
# 5. In a third terminal, start the frontend on http://localhost:5173 (first time: npm install)
cd frontend
npm install; npm run dev
```

Vite forwards `/api` to the backend on port 8080, so the browser sees a single origin and the backend needs no CORS setup. Log in with the admin account to get the review dashboard; any other account gets the wallet app.

Tests: `mvn test` in `payment-service` and `.venv\Scripts\python -m pytest` in `fraud-service`. Most backend tests use in-memory H2 with the fraud service mocked. `PostgresMigrationTest` starts a throwaway PostgreSQL 16 in Docker (Testcontainers), applies every Flyway migration, validates the entities against it and makes a payment; it is skipped when Docker isn't running. GitHub Actions runs both test suites on every push (`.github/workflows/ci.yml`), then builds the Docker images, starts the whole stack and runs the browser tests against it.

Browser tests (Playwright, `e2e/`): with the stack running (`docker compose up -d`),

```powershell
cd e2e
npm install; npx playwright install chromium
$env:E2E_ADMIN_EMAIL = "admin@upiguard.local"; $env:E2E_ADMIN_PASSWORD = "<your ADMIN_PASSWORD>"
npx playwright test
```

A real browser registers users, makes a normal payment (goes through) and a scam-like one (blocked, payer told nothing more), then logs in as admin, checks the case shows the SHAP reasons and confirms fraud. If the browser download fails, set `$env:PW_CHANNEL = "chrome"` to use the Chrome already installed.

Retrain the model: `.venv\Scripts\python -m training.train` in `fraud-service` (writes `model/model.json` and `model/metrics.json`); with reviewer labels, see [Learning from reviewers](#learning-from-reviewers-feedback-loop). Try the model on its own at http://localhost:8000/docs.

## Demo in one command

With both services running (backend started with `ADMIN_EMAIL` / `ADMIN_PASSWORD`):

```powershell
python scripts/demo.py --admin-email admin@upiguard.local --admin-password choose-a-long-password
```

Against the Docker stack, add `--api http://127.0.0.1:3000/api`. (Use `127.0.0.1`, not `localhost`: on Windows, Python tries IPv6 first and loses about 2 seconds per request.)

It makes everyday payments (allowed), sends almost a whole balance to an account created a minute earlier (blocked), runs a mule ring that forwards money in small chunks (each payment looks normal, the graph scan finds the ring), then shows the admin queue and the ring's investigation report.

## Try it by hand

```powershell
$api = "http://localhost:8080/api"
$asha = Invoke-RestMethod -Method Post "$api/auth/register" -ContentType application/json -Body '{"fullName":"Asha","email":"asha@test.com","password":"password123"}'
$bala = Invoke-RestMethod -Method Post "$api/auth/register" -ContentType application/json -Body '{"fullName":"Bala","email":"bala@test.com","password":"password123"}'
$h = @{ Authorization = "Bearer $($asha.accessToken)" }

Invoke-RestMethod -Method Post "$api/wallet/topup" -Headers $h -ContentType application/json -Body '{"amount":1000}'

$h["Idempotency-Key"] = [guid]::NewGuid().ToString()
Invoke-RestMethod -Method Post "$api/transfers" -Headers $h -ContentType application/json -Body '{"toUpiId":"bala@upiguard","amount":250.50,"note":"lunch"}'

Invoke-RestMethod "$api/transfers" -Headers $h      # history
Invoke-RestMethod "$api/wallet" -Headers $h         # balance: 749.50
```

## API

| Method | Path | Auth | Purpose |
|---|---|---|---|
| POST | `/api/auth/register` | — | Create account + wallet, returns JWT |
| POST | `/api/auth/login` | — | Returns JWT |
| GET | `/api/wallet` | JWT | UPI ID and balance |
| POST | `/api/wallet/topup` | JWT | Add demo money (max ₹50,000) |
| POST | `/api/transfers` | JWT + `Idempotency-Key` header | Send money to a UPI ID (max ₹1,00,000). 403 with status `BLOCKED` if the fraud check stops it |
| GET | `/api/transfers?page=0&size=20` | JWT | Sent and received history |
| GET | `/api/admin/cases?status=OPEN` | Admin JWT | Review queue, most urgent first (`OPEN`, `CONFIRMED_FRAUD`, `CLEARED`) |
| GET | `/api/admin/cases/{id}` | Admin JWT | Case detail: the payment with its SHAP reasons, or the ring with its wallets |
| POST | `/api/admin/cases/{id}/report` | Admin JWT | Write (or rewrite) the investigation report |
| POST | `/api/admin/cases/{id}/resolve` | Admin JWT | `{"outcome":"CONFIRMED_FRAUD"\|"CLEARED","note":"..."}`; 409 if already resolved |
| POST | `/api/admin/rings/scan` | Admin JWT | Run the mule-ring scan now (it also runs every 5 minutes) |
| GET | `/api/admin/training-labels` | Admin JWT | Resolved cases as labelled training data: payment-time features + verdict |
| GET | `/api/admin/ledger/reconciliation` | Admin JWT | Check the books now: every wallet balance equals its ledger entries, every journal sums to zero (also runs nightly at 02:30 IST) |

Fraud service (internal, localhost only): `POST /score` takes the payment context and returns `score`, `decision` (`ALLOW` / `REVIEW` / `BLOCK`), the top SHAP `reasons` and `model_version`. `POST /rings` takes payment edges and returns mule rings; `POST /report` writes a case report.

## Fraud model (Phase 2)

Trained on 60,000 synthetic payments (3.3% fraud) built from four patterns in public RBI/NPCI advisories: account takeover, money mules, social-engineering scams and throwaway new accounts. Legit traffic overlaps on purpose (merchants, rent payments, new contacts), and some fraud is subtle. The test set is the **newest 20%** of payments (the last ~12 of 60 days), not a random 20%: a model always scores payments that happen after the ones it learned from, and a random split lets it peek at the future. Results (`fraud-service/model/metrics.json`):

| Metric | Time split (current) | Random split (earlier) |
|---|---|---|
| PR-AUC | 0.882 | 0.889 |
| ROC-AUC | 0.967 | 0.969 |
| At REVIEW threshold (0.5) | 90% precision, 78% recall | 92% precision, 77% recall |
| At BLOCK threshold (0.9) | 97% precision, 61% recall | 98% precision, 64% recall |

These numbers come from synthetic data and only show that the pipeline works; they are not a claim about real-world fraud.

## Learning from reviewers (feedback loop)

Every reviewer decision becomes training data, and a retrained model only goes live if it beats the current one.

1. **Features are kept with each payment**: the exact raw facts sent for scoring (amounts, counts, account ages; no names or UPI IDs) are stored in `transactions.fraud_features`, so a verdict reached days later is paired with what the model saw at payment time, not with recomputed values.
2. **Export**: `GET /api/admin/training-labels` (or `python scripts/export_labels.py --admin-email ... --admin-password ... --out labels.json`) returns features + verdict: 1 = confirmed fraud, 0 = cleared. A resolved ring labels each of its payments; a payment's own case overrides its ring's verdict.
3. **Champion vs challenger**: `python -m training.retrain --labels labels.json` trains a challenger on the synthetic training data plus the older 70% of reviewer labels (each weighted 5×, since a real verdict is worth more than a synthetic row). Champion and challenger are tested on data neither trained on: the newest synthetic payments and the newest 30% of verdicts. The challenger is promoted (`--promote`) only if it is not worse on either; the old model is archived in `model/archive/`, and every run is logged in `model/registry.json`.

In a local run with 31 reviewer labels, the champion flagged legitimate high-frequency payments that reviewers had cleared (log loss 1.09 on held-out verdicts); the challenger, having learned from earlier "cleared" verdicts, scored 0.035 on the same unseen payments while matching the champion on synthetic data (PR-AUC 0.8825 vs 0.8818). Nine held-out verdicts is far too few to trust in production; the promotion rule and registry are what scale.

| Decision | What happens to the payment |
|---|---|
| ALLOW | Goes through |
| REVIEW | Goes through, flagged for the review queue (Phase 3) |
| BLOCK | No money moves; saved with status `BLOCKED` and its reasons |
| UNSCORED | Fraud service down or slow (800 ms timeout): goes through, flagged (fail-open) |

REVIEW, BLOCK and UNSCORED payments each open a review case.

## Mule rings and the review queue (Phase 3)

Every 5 minutes the backend sends the last 72 hours of successful payments to the fraud service as a graph (wallet IDs only). `fraud-service/app/rings.py` (networkx) marks an account as a **mule** if it received from 3 or more different wallets and passed on at least 70% of the money. Mules that pay the same account, or each other, form a **ring**; accounts that receive from 2 or more of its mules are its **collectors**. Each ring becomes one review case, recognised again on later scans by a fingerprint of its mules and collectors.

The two detectors catch different things. In the end-to-end test, mules that cashed out ₹10,000 in one go were blocked by the XGBoost model. When they forwarded the same money in ₹3,000 chunks, every payment looked normal (ALLOW), and only the graph scan found the ring.

An admin opens a case, asks for a report, and resolves it as `CONFIRMED_FRAUD` or `CLEARED`. The report is written by Claude (`claude-opus-5-5`) from facts the system has already computed: amounts, scores, SHAP reasons and ring statistics. Without an API key, or if the call fails, a template report is used instead.

## Frontend (Phase 4)

`frontend/` is React + Vite with React Router and no other runtime libraries.

- **User app** (`pages/Home.jsx`): balance and UPI ID, demo top-up, pay form, paged history.
- **Admin dashboard** (`pages/AdminQueue.jsx`, `pages/AdminCase.jsx`): queue tabs (open / confirmed / cleared), manual ring scan, case detail with SHAP reason bars (for a payment) or a paying wallets → mules → collectors view (for a ring), generate or rewrite the report, resolve.

## Double-entry ledger

Every money movement is recorded in `ledger_entries` as a **journal** whose entries sum to zero, the way banks keep books:

| Movement | Entries (amounts signed from each account's point of view) |
|---|---|
| Transfer ₹250 Asha → Bala | Asha's wallet −25,000 paise · Bala's wallet +25,000 paise |
| Top-up ₹500 | `bank_topups` (external) −50,000 · wallet +50,000 |
| Blocked or failed payment | nothing: no money moved |

- **The ledger is the source of truth**; `wallets.balance_paise` is a cached copy for fast reads and row locks, updated in the same database transaction, so the two can't drift apart on a crash.
- **Append-only**: a PostgreSQL trigger rejects any `UPDATE` or `DELETE` on ledger entries. Mistakes are fixed with a new reversing journal, so history can't be rewritten.
- **Reconciliation** (nightly, and `GET /api/admin/ledger/reconciliation`) proves that every wallet's cached balance equals the sum of its entries and that no journal creates or destroys money. A balance edited directly in the database is reported (there's a test that does exactly that).
- **Migration of existing money**: `V4__ledger.sql` gives every funded wallet an opening-balance journal (against an `opening_balances` account), so the books balance from day one. On the local development database: 154 wallets, ₹28.75 lakh, 0 mismatches after migrating.
- **Tested under real contention**: 8 threads send 400 payments in every direction between 5 wallets on real PostgreSQL. No deadlocks, total money unchanged, reconciliation clean.

## Rate limiting (Phase 5)

Token buckets in the backend (`payment-service/.../ratelimit/`), checked after authentication so each request is counted against the right caller. Over the limit the API returns `429` with a `Retry-After` header.

| Rule | Counted per | Limit | Why |
|---|---|---|---|
| `POST /api/auth/login` | client IP | 10 / min | Slows password guessing |
| `POST /api/auth/register` | client IP | 20 / min | Slows bulk creation of throwaway accounts (mule farms) |
| `POST /api/transfers`, `/api/wallet/topup` | user | 20 / min | Caps how fast a stolen session can drain a wallet |
| `POST /api/admin/cases/*/report`, `/api/admin/rings/scan` | user | 5 / min | Reports call a paid LLM API; scans read 72 hours of payments |
| everything else under `/api` | user (or IP) | 120 / min | General abuse cap |

Limits are in `application.yml` (`app.rate-limit`).

**Account lockout**: 5 wrong passwords for one account within 15 minutes, from any number of IPs, lock that account for 15 minutes (`app.login-lockout`). While locked, even the right password is refused with `429`. This covers what the per-IP limit can't: guesses spread over many IPs.

## Metrics

Measured with `python scripts/bench.py` against the full Docker stack on a Windows laptop (Docker Desktop), so every payment goes through nginx → Spring Boot → fraud model → PostgreSQL:

| Metric | Value |
|---|---|
| Payment latency, end to end, including fraud scoring | p50 104 ms · p95 136 ms · p99 148 ms |
| Throughput (10 users paying concurrently, all into one wallet) | ~90 payments/s |
| Rate limit, money (25 rapid top-ups from one user) | 20 allowed, 5 refused with 429 |
| Rate limit, login (12 bad passwords from one IP) | refused with 429 once the 10/min bucket is empty |
| Memory at rest | backend ~440 MB, fraud service ~410 MB, PostgreSQL ~70 MB, nginx ~20 MB |
| Tests | 42 backend (JUnit) + 16 fraud service (pytest) + 2 browser end-to-end (Playwright, against the full Docker stack), all in CI on every push |

All payments in the benchmark go to one wallet, so they queue on that wallet's row lock; this is the worst case for a single merchant. Fraud model quality is in [Fraud model](#fraud-model-phase-2). Numbers are from one laptop, not a production load test.

## Design decisions (interview talking points)

- **Money is stored in paise as whole numbers**, never as floating point, so ₹0.10 + ₹0.20 is exactly ₹0.30.
- **Transfers are atomic**: the debit, credit, ledger journal and transaction record happen in one database transaction, so a crash halfway changes nothing.
- **Double-entry ledger, not just a balance column**: a balance that is only ever edited in place can't explain itself. Immutable journals that sum to zero give a full audit trail, and a reconciliation can prove no money appeared or vanished. The balance column stays as a cache because summing a wallet's history on every payment would get slower forever.
- **Reconciliation reads one snapshot**: it runs at REPEATABLE READ, so payments committing while it runs can't produce false alarms.
- **Row locks in a fixed order**: both wallets are locked with `SELECT ... FOR UPDATE`, lowest ID first, so two simultaneous transfers A→B and B→A cannot deadlock.
- **Locks are taken before balances are read**: wallets are looked up by ID only, then loaded with the lock, so the code never works with a stale balance.
- **Idempotency keys**: a retried request with the same key returns the original transaction instead of charging twice. A database unique constraint catches two identical requests that arrive at the same moment.
- **Security**: BCrypt password hashing, stateless JWT (HS256), login errors that don't reveal whether an email exists, database port bound to localhost only.
- **One feature function for training and serving**: the backend sends raw facts (amount, balance, account ages, recent counts) and `features.py` turns them into model inputs both when building the training set and when scoring live, so there is no train/serve skew.
- **SHAP explanations that match the score exactly**: XGBoost's built-in TreeSHAP (`pred_contribs`) gives each feature's push in log-odds; they sum to the model output, and a test checks that.
- **Fraud check before the row locks**: the HTTP call happens before `SELECT ... FOR UPDATE`, so a slow model never blocks other payments to the same wallets.
- **Blocked payments are saved, not thrown**: throwing would roll back the record; returning it keeps an audit trail and makes retries with the same Idempotency-Key return the same answer without re-scoring.
- **Reasons are hidden from the payer**: the API only says `BLOCKED`; reasons and model version are stored for reviewers, because telling a fraudster why teaches them what to change.
- **The LLM explains, it never decides**: it writes the report only from computed facts, and a human resolves the case. It sees wallet numbers, never names, emails or UPI IDs. The payer's free-text note is left out, because user-written text could carry instructions aimed at the model (prompt injection).
- **Reports on demand, outside any database transaction**: an LLM call takes seconds and costs money, so it runs only when an admin asks. No transaction or connection is held open while waiting, so payments are never starved of database connections.
- **Targeted UPDATEs for case changes**: resolving runs `UPDATE ... WHERE status = 'OPEN'` and checks the row count, so two admins can't both resolve a case (the second gets 409). Saving a whole stale entity after a slow report could have silently undone someone else's resolution.
- **Payment and case commit together**: a flagged payment opens its case in the same database transaction, so there is never a REVIEW payment without a case.
- **Graph scan off the payment path**: ring detection is a scheduled batch job, so it never adds latency to a payment. It is `synchronized` so a manual scan and the scheduled one can't insert the same ring twice; with several backend instances this would need a shared lock (e.g. ShedLock).
- **Admins are created from config, not the API**: registration always creates USER accounts; `/api/admin/**` requires the ADMIN role in the JWT.
- **Time-based test split**: random splits overstate accuracy for anything that drifts over time; testing on the newest payments cost 0.007 PR-AUC here and is the number that would hold up.
- **Features frozen at payment time**: recomputing features when a case is resolved would leak later information (e.g. the receiver's activity after the payment) into training. Storing the exact request avoids that and keeps training and serving identical.
- **A model must earn its promotion**: retraining never replaces the live model blindly. It must not be worse on held-out synthetic data or on held-out real verdicts, and every comparison is recorded, so a bad label batch can't quietly degrade fraud detection.
- **No class re-weighting**: keeps scores meaningful as probabilities, so the 0.5 / 0.9 thresholds mean what they say. PR-AUC is reported instead of accuracy, since "always legit" would already be 97% accurate.
- **One Idempotency-Key per intended payment in the UI**: the key is kept when a request fails with a network error or 5xx, so pressing Pay again replays the same payment instead of charging twice. It is dropped after a final answer (success, BLOCKED, validation error) or when the user edits the form.
- **Amounts stay strings in the browser**: the form sends `"250.50"` as typed and the backend parses it to BigDecimal, so JavaScript floating point never touches money.
- **The UI tells a blocked payer nothing more than the API does**: "blocked for your safety, no money left your wallet".
- **Client-side role checks are navigation only**: the JWT's role picks which pages to show; every admin call is still checked by the backend.
- **LLM reports are shown as plain text**, never inserted as HTML, so model output can't inject markup or scripts.
- **The token is kept in sessionStorage**: it is gone when the tab closes, and the app logs out when the JWT expires. Any XSS could still read it; an httpOnly cookie would need CSRF protection on the backend.
- **Token bucket rate limits, per user where possible**: a bucket allows a short burst, then paces requests at the refill rate. Logged-in calls are limited per JWT subject, so many users behind one office or mobile-carrier IP don't block each other; only login and register, where there is no user yet, go by IP.
- **Limits run after authentication, not before**: an unauthenticated request to a protected endpoint is rejected (401) before it can use up anyone's bucket.
- **The client IP can't be faked with a header**: Caddy overwrites `X-Forwarded-For` with the real address, nginx trusts it only from the private Docker network, and Tomcat (`forward-headers-strategy: native`) trusts nginx the same way. Reading the header blindly would let an attacker pick a new IP per request and skip the login limit.
- **In-memory buckets, with idle ones swept away**: a fully refilled bucket behaves like a new one, so it is dropped and memory tracks only recent callers. With several backend instances the buckets would move to Redis so all instances share one count.
- **Health-checked startup order**: Compose starts the backend only after PostgreSQL accepts connections and the fraud model has loaded, and nginx only after the backend's readiness probe passes. Only the `health` actuator endpoint is exposed, without details.
- **Small, non-root images**: multi-stage builds ship a JRE (not the JDK and Maven), the built frontend in nginx (not Node), and only the fraud service's serving code and model (not the training data). Containers run as non-root users.
- **Strict security headers from nginx**: a Content-Security-Policy allowing only the app's own scripts, plus `nosniff`, `frame-ancestors 'none'` and no referrer, since the app loads nothing from third parties.
- **Account lockout tracked per email, registered or not**: an unknown email locks exactly like a real one, so a lock never reveals which emails have accounts. The trade-off is that anyone can lock someone else out for 15 minutes by guessing wrong on purpose; the lock is short for that reason, and the per-IP limit caps how many accounts one attacker can lock.
- **A locked account refuses even the right password**: otherwise the lock would only slow guessing down. While locked, the password isn't checked at all, which also spares the BCrypt work.
- **Browser tests run against the real stack, not mocks**: the same Docker images users get, so they catch what unit tests can't, e.g. nginx routing, the frontend's handling of a 403 BLOCKED, and the admin seeing reasons the payer never sees.
