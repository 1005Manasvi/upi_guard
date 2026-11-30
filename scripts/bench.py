"""Measures payment latency end to end (API -> fraud scoring -> database) and checks the rate limits.

Each simulated user pays in its own thread, so payments run concurrently. Stays inside the default
rate limits: one top-up plus 19 payments per user (money: 20/min) and 12 registrations per IP (20/min).

  python scripts/bench.py --api http://127.0.0.1:3000/api --users 10

Standard library only.
"""
import argparse
import json
import statistics
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
from collections import Counter

sys.stdout.reconfigure(encoding="utf-8")


def call(base, method, path, body=None, token=None, idem=False):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if idem:
        headers["Idempotency-Key"] = str(uuid.uuid4())
    req = urllib.request.Request(base + path, method=method, headers=headers,
                                 data=json.dumps(body).encode() if body is not None else None)
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"null")


def pct(values, p):
    values = sorted(values)
    return values[min(len(values) - 1, int(round(p / 100 * (len(values) - 1))))]


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--api", default="http://127.0.0.1:3000/api")
    ap.add_argument("--users", type=int, default=10)
    ap.add_argument("--payments", type=int, default=19, help="payments per user; with the top-up this fills the 20/min money limit")
    args = ap.parse_args()
    base = args.api.rstrip("/")
    run = uuid.uuid4().hex[:6]

    print(f"Registering {args.users + 1} accounts...")
    payee_status, payee = call(base, "POST", "/auth/register",
                               {"fullName": "Payee", "email": f"payee-{run}@bench.local", "password": "password123"})
    if payee_status != 201:
        sys.exit(f"Register failed: {payee_status} {payee}")
    payee_upi = call(base, "GET", "/wallet", token=payee["accessToken"])[1]["upiId"]

    tokens = []
    for i in range(args.users):
        s, b = call(base, "POST", "/auth/register",
                    {"fullName": f"Bench {i}", "email": f"bench{i}-{run}@bench.local", "password": "password123"})
        if s != 201:
            sys.exit(f"Register failed: {s} {b}")
        tokens.append(b["accessToken"])
        call(base, "POST", "/wallet/topup", {"amount": 50000}, token=b["accessToken"])

    latencies, outcomes, lock = [], Counter(), threading.Lock()

    def payer(token):
        for _ in range(args.payments):
            t0 = time.perf_counter()
            s, b = call(base, "POST", "/transfers", {"toUpiId": payee_upi, "amount": "120.00", "note": "bench"},
                        token=token, idem=True)
            ms = (time.perf_counter() - t0) * 1000
            with lock:
                latencies.append(ms)
                outcomes[b.get("status") if isinstance(b, dict) and b.get("status") else f"HTTP {s}"] += 1

    print(f"Sending {args.users * args.payments} payments from {args.users} concurrent users...")
    t0 = time.perf_counter()
    threads = [threading.Thread(target=payer, args=(t,)) for t in tokens]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - t0

    print(f"\nPayments: {len(latencies)} in {wall:.1f}s ({len(latencies) / wall:.0f}/s)")
    print(f"Latency ms  p50 {pct(latencies, 50):.0f}  p95 {pct(latencies, 95):.0f}  "
          f"p99 {pct(latencies, 99):.0f}  max {max(latencies):.0f}  mean {statistics.mean(latencies):.0f}")
    print("Outcomes:", dict(outcomes))

    # Rate limits: a fresh burst from one user (top-ups count against the same 20/min "money" bucket).
    s, b = call(base, "POST", "/auth/register",
                {"fullName": "Burst", "email": f"burst-{run}@bench.local", "password": "password123"})
    burst = Counter(call(base, "POST", "/wallet/topup", {"amount": 1}, token=b["accessToken"])[0] for _ in range(25))
    print(f"\n25 rapid top-ups from one user -> {dict(burst)}")

    codes = [call(base, "POST", "/auth/login", {"email": f"nobody-{run}@bench.local", "password": "wrong-password"})[0]
             for _ in range(12)]
    print(f"12 bad logins from one IP -> {codes}")


if __name__ == "__main__":
    main()
