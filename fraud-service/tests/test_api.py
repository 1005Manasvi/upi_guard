import math
from datetime import datetime, timedelta, timezone

import numpy as np
import xgboost as xgb
from fastapi.testclient import TestClient

from app.features import FEATURES, TransactionContext, to_features
from app.main import app, model

client = TestClient(app)
NOW = datetime(2026, 11, 30, 8, 0, tzinfo=timezone.utc)  # 13:30 IST


def payment(**overrides) -> dict:
    body = {
        "amount_paise": 50_000,
        "created_at": NOW.isoformat(),
        "sender_balance_paise": 1_000_000,
        "sender_account_created_at": (NOW - timedelta(days=400)).isoformat(),
        "sender_tx_count_30d": 15,
        "sender_avg_amount_paise_30d": 60_000,
        "sender_tx_count_1h": 0,
        "receiver_account_created_at": (NOW - timedelta(days=700)).isoformat(),
        "paid_receiver_before": True,
        "receiver_distinct_senders_24h": 1,
    }
    return body | overrides


def test_everyday_payment_is_allowed():
    r = client.post("/score", json=payment())
    assert r.status_code == 200
    assert r.json()["decision"] == "ALLOW"


def test_payment_to_fresh_mule_account_is_blocked_with_reasons():
    r = client.post("/score", json=payment(
        amount_paise=4_000_000,
        sender_balance_paise=4_100_000,
        paid_receiver_before=False,
        receiver_account_created_at=(NOW - timedelta(days=1)).isoformat(),
        receiver_distinct_senders_24h=15,
    )).json()
    assert r["decision"] == "BLOCK"
    assert r["reasons"], "a blocked payment must say why"
    assert {x["feature"] for x in r["reasons"]} & {"receiver_distinct_senders_24h", "receiver_account_age_days",
                                                    "amount_vs_avg", "balance_used_ratio"}
    assert all(x["impact"] > 0 for x in r["reasons"])


def test_shap_values_add_up_to_the_score():
    ctx = TransactionContext(**payment(paid_receiver_before=False, sender_tx_count_1h=4))
    dm = xgb.DMatrix(np.array([to_features(ctx)]), feature_names=FEATURES)
    contribs = model.booster.predict(dm, pred_contribs=True)[0]
    prob = model.booster.predict(dm)[0]
    assert math.isclose(1 / (1 + math.exp(-contribs.sum())), prob, rel_tol=1e-4)


def test_sender_without_history_is_scored():
    r = client.post("/score", json=payment(sender_tx_count_30d=0, sender_avg_amount_paise_30d=0))
    assert r.status_code == 200


def test_invalid_amount_is_rejected():
    assert client.post("/score", json=payment(amount_paise=0)).status_code == 422
