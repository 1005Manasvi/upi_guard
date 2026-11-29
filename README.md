# UPI Guard — Payment Platform with Explainable Fraud Detection

[![CI](https://github.com/1005Manasvi/upi_guard/actions/workflows/ci.yml/badge.svg)](https://github.com/1005Manasvi/upi_guard/actions/workflows/ci.yml)

A UPI-style payment platform: users get a wallet and a UPI ID and send money to each other. Every transaction is scored by a fraud service that explains its decision, a transaction graph finds money-mule rings, and flagged cases go to a human review queue.

## Build phases

| Phase | What gets built | Status |
|---|---|---|
| 1 | Payment backend (Spring Boot + PostgreSQL): register/login (JWT), wallets, UPI IDs, safe transfers, duplicate-payment protection, history | ✅ Done |
| 2 | Fraud service (Python FastAPI): transaction features, XGBoost model, SHAP explanations; backend scores every transfer | ✅ Done |
| 3 | Mule-ring detection on the transaction graph + LLM-written investigation report + admin review queue | ✅ Done |
| 4 | React frontend: user app (pay, history) and admin dashboard (flagged cases) | ⏳ |
| 5 | Rate limiting, Docker Compose for everything, deployment, README with metrics, demo video | ⏳ |

## Run it (Windows PowerShell)

```powershell
# 1. Start PostgreSQL (only reachable from this laptop)
docker compose up -d

# 2. Set a JWT signing secret (random, at least 32 characters)
$b = New-Object byte[] 48; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
$env:JWT_SECRET = [Convert]::ToBase64String($b)

# 3. Start the fraud service on http://localhost:8000 (first time: create the venv)
cd fraud-service
py -3.12 -m venv .venv; .venv\Scripts\pip install -r requirements.txt
.venv\Scripts\python -m uvicorn app.main:app --host 127.0.0.1 --port 8000

# Optional: let Claude write investigation reports (without a key, a plain template report is used)
$env:ANTHROPIC_API_KEY = "sk-ant-..."

# 4. In a second terminal (set JWT_SECRET there too), run the backend on http://localhost:8080.
#    ADMIN_EMAIL / ADMIN_PASSWORD (12+ characters) create the admin account on first start.
cd payment-service
$env:ADMIN_EMAIL = "admin@upiguard.local"; $env:ADMIN_PASSWORD = "choose-a-long-password"
mvn spring-boot:run
```

Tests: `mvn test` in `payment-service` and `.venv\Scripts\python -m pytest` in `fraud-service`. Most backend tests use in-memory H2 with the fraud service mocked. `PostgresMigrationTest` starts a throwaway PostgreSQL 16 in Docker (Testcontainers), applies every Flyway migration, validates the entities against it and makes a payment; it is skipped when Docker isn't running. GitHub Actions runs both test suites on every push (`.github/workflows/ci.yml`).

Retrain the model: `.venv\Scripts\python -m training.train` in `fraud-service` (writes `model/model.json` and `model/metrics.json`). Try the model on its own at http://localhost:8000/docs.

## Demo in one command

With both services running (backend started with `ADMIN_EMAIL` / `ADMIN_PASSWORD`):

```powershell
python scripts/demo.py --admin-email admin@upiguard.local --admin-password choose-a-long-password
```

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

Fraud service (internal, localhost only): `POST /score` takes the payment context and returns `score`, `decision` (`ALLOW` / `REVIEW` / `BLOCK`), the top SHAP `reasons` and `model_version`. `POST /rings` takes payment edges and returns mule rings; `POST /report` writes a case report.

## Fraud model (Phase 2)

Trained on 60,000 synthetic payments (3.3% fraud) built from four patterns in public RBI/NPCI advisories: account takeover, money mules, social-engineering scams and throwaway new accounts. Legit traffic overlaps on purpose (merchants, rent payments, new contacts), and some fraud is subtle. Test-set results (`fraud-service/model/metrics.json`):

| Metric | Value |
|---|---|
| PR-AUC | 0.889 |
| ROC-AUC | 0.969 |
| At REVIEW threshold (0.5) | 92% precision, 77% recall |
| At BLOCK threshold (0.9) | 98% precision, 64% recall |

These numbers come from synthetic data and only show that the pipeline works; they are not a claim about real-world fraud.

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

## Design decisions (interview talking points)

- **Money is stored in paise as whole numbers**, never as floating point, so ₹0.10 + ₹0.20 is exactly ₹0.30.
- **Transfers are atomic**: the debit, credit and transaction record happen in one database transaction, so a crash halfway changes nothing.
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
- **No class re-weighting**: keeps scores meaningful as probabilities, so the 0.5 / 0.9 thresholds mean what they say. PR-AUC is reported instead of accuracy, since "always legit" would already be 97% accurate.
