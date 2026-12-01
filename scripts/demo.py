"""Plays the whole UPI Guard story against a running backend, in about a minute.

  1. Everyday payments between friends        -> allowed
  2. A large payment to a brand-new account   -> blocked by the model
  3. A mule ring that forwards in small chunks -> each payment looks normal, the graph scan finds the ring
  4. The admin opens the queue and gets an investigation report for the ring

Needs payment-service (started with ADMIN_EMAIL / ADMIN_PASSWORD) and fraud-service running.
Uses only the Python standard library:

  python scripts/demo.py --admin-email admin@upiguard.local --admin-password choose-a-long-password
"""
import argparse
import json
import random
import sys
import time
import urllib.error
import urllib.request
import uuid

sys.stdout.reconfigure(encoding="utf-8")


class Api:
    def __init__(self, base: str):
        self.base = base.rstrip("/")

    def call(self, method: str, path: str, body=None, token=None, idempotent=False):
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if idempotent:
            # One key per intended payment, reused if the request is retried after a 429.
            headers["Idempotency-Key"] = str(uuid.uuid4())
        data = json.dumps(body).encode() if body is not None else None
        for _ in range(3):
            req = urllib.request.Request(self.base + path, data=data, method=method, headers=headers)
            try:
                with urllib.request.urlopen(req, timeout=120) as r:
                    return r.status, json.loads(r.read() or b"null")
            except urllib.error.HTTPError as e:
                if e.code != 429:
                    raw = e.read() or b"null"
                    try:
                        return e.code, json.loads(raw)
                    except json.JSONDecodeError:  # a proxy error page (e.g. 502 while the backend starts)
                        return e.code, {"detail": f"HTTP {e.code} from the proxy; is payment-service up?"}
                wait = int(e.headers.get("Retry-After", "5"))
                print(f"   (rate limited on {path}, waiting {wait}s as the server asked)")
                time.sleep(wait)
        return 429, None


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--api", default="http://127.0.0.1:8080/api")
    p.add_argument("--admin-email", required=True)
    p.add_argument("--admin-password", required=True)
    args = p.parse_args()
    api = Api(args.api)
    run = f"{random.randint(1000, 9999)}"  # keeps emails unique, so the demo can run many times

    def user(name: str, topup: int = 0) -> dict:
        status, body = api.call("POST", "/auth/register", {
            "fullName": name.title(), "email": f"{name}{run}@demo.test", "password": "password123"})
        if status != 201:
            sys.exit(f"Could not register {name}: {status} {body}. Is payment-service running?")
        u = {"token": body["accessToken"], "upi": f"{name}{run}@upiguard"}
        if topup:
            api.call("POST", "/wallet/topup", {"amount": topup}, u["token"])
        return u

    def pay(sender: dict, receiver: dict, rupees: float) -> str:
        status, body = api.call("POST", "/transfers", {"toUpiId": receiver["upi"], "amount": rupees},
                                sender["token"], idempotent=True)
        return body.get("status", str(status)) if isinstance(body, dict) else str(status)

    print("1) Everyday payments between friends")
    friends = [user(n, 20_000) for n in ("asha", "bala", "chetan", "divya")]
    outcomes = [pay(friends[i % 4], friends[(i + 1) % 4], amt)
                for i, amt in enumerate([250, 120.5, 499, 80, 300, 150, 60, 220])]
    print(f"   {len(outcomes)} payments: {', '.join(sorted(set(outcomes)))}")

    print("2) Almost the whole balance sent to an account created a minute ago")
    newbie = user("newbie")
    print(f"   ₹19,000 asha -> newbie: {pay(friends[0], newbie, 19_000)}")

    print("3) Mule ring: 8 victims pay 2 mules, who forward in ₹3,000 chunks to one collector")
    mules = [user("mulea"), user("muleb")]
    boss = user("boss")
    victim_results = [pay(user(f"victim{i}", 10_000), mules[i % 2], 3_000) for i in range(8)]
    chunk_results = [pay(m, boss, 3_000) for _ in range(3) for m in mules]
    print(f"   victim payments: {', '.join(sorted(set(victim_results)))}; "
          f"mule forwards: {', '.join(sorted(set(chunk_results)))}")

    print("4) Admin works the review queue")
    status, body = api.call("POST", "/auth/login", {"email": args.admin_email, "password": args.admin_password})
    if status != 200:
        sys.exit(f"Admin login failed ({status}). Start payment-service with ADMIN_EMAIL / ADMIN_PASSWORD set.")
    admin = body["accessToken"]
    _, scan = api.call("POST", "/admin/rings/scan", token=admin)
    print(f"   ring scan: {scan}")
    _, cases = api.call("GET", "/admin/cases", token=admin)
    for c in cases[:8]:
        print(f"   #{c['id']:<4} {c['kind']:<11} priority {c['priority']:.2f}  {c['headline']}")
    ring = next((c for c in cases if c["kind"] == "RING"), None)
    if ring:
        print(f"\n   Report for case #{ring['id']} (may take a few seconds):\n")
        _, detail = api.call("POST", f"/admin/cases/{ring['id']}/report", token=admin)
        print("   " + (detail.get("report") or str(detail)).replace("\n", "\n   "))
        print(f"\n   (written by: {detail.get('reportSource')})")


if __name__ == "__main__":
    main()
