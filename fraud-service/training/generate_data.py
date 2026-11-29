"""Generates synthetic UPI payments with labelled fraud patterns.

Real UPI fraud data is not public, so each row is built the way payment-service would see it
(same TransactionContext fields), with four fraud patterns from public RBI/NPCI advisories:

  takeover   - stolen account: unusually large amount, empties the wallet, often at night, bursts
  mule       - money sent to a days-old account that is collecting from many strangers
  scam       - victim is talked into paying a new contact (fake KYC, refund, job offers)
  new_acct   - account opened just to cash out, pays a large sum straight away

Legitimate traffic deliberately overlaps (merchants receive from many people, some people pay
new contacts late at night) so the model has to combine signals instead of using one rule.
"""
from datetime import datetime, timedelta, timezone

import numpy as np

from app.features import TransactionContext

START = datetime(2026, 10, 1, tzinfo=timezone.utc)
FRAUD_SHARE = {"takeover": 0.012, "mule": 0.008, "scam": 0.008, "new_acct": 0.004}  # ~3.2% total
LABEL_NOISE = 0.04  # share of fraud rows that look completely normal (missed by design)
KEEP_NORMAL = 0.3   # chance that each fraud signal keeps its normal value instead (subtle fraud)

# Hour-of-day weights in IST for normal payments: quiet at night, busy at lunch and evening.
DAY_HOURS = np.array([1, 0.5, 0.3, 0.3, 0.4, 1, 2, 4, 6, 7, 8, 8, 9, 8, 7, 7, 7, 8, 9, 10, 9, 7, 5, 2], float)
NIGHT_HOURS = np.array([8, 9, 9, 8, 6, 3] + [1] * 16 + [4, 6], float)


def _hour_to_utc(rng, hours_ist):
    day = rng.integers(0, 60, len(hours_ist))
    seconds = (day * 86400 + (hours_ist - 5.5) * 3600 + rng.integers(0, 3600, len(hours_ist))).astype(int)
    return [START + timedelta(seconds=int(s)) for s in seconds]


def _legit(rng, n):
    count = rng.poisson(12, n) * (rng.random(n) > 0.08)  # 8% have no recent history
    avg = rng.lognormal(np.log(800), 1.0, n)
    amount = np.where(count > 0, avg * rng.lognormal(0, 0.6, n), rng.lognormal(np.log(800), 1.0, n))
    merchant = rng.random(n) < 0.15
    one_off = rng.random(n) < 0.05  # rent, fees, a gadget: big compared with usual spending
    amount = np.where(one_off, amount * rng.lognormal(np.log(5), 0.6, n), amount)
    return dict(
        amount=amount, avg=np.where(count > 0, avg, 0), count=count,
        balance=amount * np.where(rng.random(n) < 0.08, 1.0, 1 + rng.exponential(4, n)),
        hour=rng.choice(24, n, p=DAY_HOURS / DAY_HOURS.sum()),
        sender_age=1 + rng.exponential(400, n),
        burst=rng.poisson(0.3, n),
        paid_before=rng.random(n) < np.where(one_off, 0.3, 0.65),
        receiver_age=np.where(rng.random(n) < 0.08, rng.exponential(5, n), 30 + rng.exponential(500, n)),
        receiver_senders=np.where(merchant, rng.poisson(25, n), rng.poisson(0.5, n)),
    )


def _fraud(rng, n, kind):
    normal = _legit(rng, n)
    d = dict(normal)  # start from normal behaviour, then overwrite what the pattern changes
    if kind == "takeover":
        d["count"] = np.maximum(d["count"], 3)
        d["avg"] = np.where(d["avg"] > 0, d["avg"], 800)
        d["amount"] = d["avg"] * rng.lognormal(np.log(5), 0.7, n)
        d["balance"] = d["amount"] / rng.uniform(0.6, 1.0, n)
        d["hour"] = np.where(rng.random(n) < 0.5, rng.choice(24, n, p=NIGHT_HOURS / NIGHT_HOURS.sum()), d["hour"])
        d["burst"] = rng.poisson(3, n)
        d["paid_before"] = rng.random(n) < 0.05
        d["receiver_age"] = rng.exponential(40, n)
        d["receiver_senders"] = rng.poisson(3, n)
    elif kind == "mule":
        d["amount"] = rng.lognormal(np.log(3000), 0.8, n)
        d["paid_before"] = rng.random(n) < 0.02
        d["receiver_age"] = rng.exponential(5, n)
        d["receiver_senders"] = rng.poisson(12, n)
    elif kind == "scam":
        d["amount"] = np.where(d["avg"] > 0, d["avg"], 800) * rng.lognormal(np.log(4), 0.7, n)
        d["balance"] = d["amount"] / rng.uniform(0.3, 1.0, n)
        d["burst"] = rng.poisson(1.5, n)
        d["paid_before"] = rng.random(n) < 0.05
        d["receiver_age"] = rng.exponential(20, n)
        d["receiver_senders"] = rng.poisson(4, n)
    elif kind == "new_acct":
        d["sender_age"] = rng.uniform(0, 3, n)
        d["count"] = rng.integers(0, 3, n)
        d["avg"] = np.where(d["count"] > 0, rng.lognormal(np.log(500), 0.5, n), 0)
        d["amount"] = rng.lognormal(np.log(15000), 0.6, n)
        d["balance"] = d["amount"] / rng.uniform(0.8, 1.0, n)
        d["paid_before"] = np.zeros(n, bool)
        d["receiver_age"] = rng.exponential(15, n)
    for key in d:  # make some fraud subtle: each signal can stay at its normal value
        if key not in ("amount", "avg", "count", "balance"):
            d[key] = np.where(rng.random(n) < KEEP_NORMAL, normal[key], d[key])
    return d


def _rows(rng, d):
    created = _hour_to_utc(rng, d["hour"])
    amount = np.clip(np.round(d["amount"] * 100), 100, 10_000_000).astype(int)  # ₹1 .. ₹1,00,000
    for i in range(len(amount)):
        yield TransactionContext(
            amount_paise=int(amount[i]),
            created_at=created[i],
            sender_balance_paise=int(max(amount[i], round(d["balance"][i] * 100))),
            sender_account_created_at=created[i] - timedelta(days=float(d["sender_age"][i])),
            sender_tx_count_30d=int(d["count"][i]),
            sender_avg_amount_paise_30d=float(d["avg"][i] * 100),
            sender_tx_count_1h=int(d["burst"][i]),
            receiver_account_created_at=created[i] - timedelta(days=float(d["receiver_age"][i])),
            paid_receiver_before=bool(d["paid_before"][i]),
            receiver_distinct_senders_24h=int(d["receiver_senders"][i]),
        )


def generate(n: int = 60_000, seed: int = 42) -> tuple[list[TransactionContext], np.ndarray]:
    rng = np.random.default_rng(seed)
    contexts, labels = [], []
    n_fraud = 0
    for kind, share in FRAUD_SHARE.items():
        k = int(n * share)
        contexts += _rows(rng, _fraud(rng, k, kind))
        n_fraud += k
    hidden = int(n_fraud * LABEL_NOISE)  # fraud that looks normal
    contexts += _rows(rng, _legit(rng, hidden))
    labels = [1] * (n_fraud + hidden)
    n_legit = n - len(labels)
    contexts += _rows(rng, _legit(rng, n_legit))
    labels += [0] * n_legit
    return contexts, np.array(labels)
