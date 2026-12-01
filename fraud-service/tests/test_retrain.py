import json
import shutil
from datetime import datetime, timedelta, timezone

import numpy as np
import pytest

from app.model import MODEL_DIR
from training import retrain
from training.generate_data import generate
from training.train import time_split

T0 = datetime(2026, 11, 1, tzinfo=timezone.utc)


def ctx(minutes: int, **over) -> dict:
    at = T0 + timedelta(minutes=minutes)
    body = {
        "amount_paise": 50_000, "created_at": at.isoformat(), "sender_balance_paise": 1_000_000,
        "sender_account_created_at": (at - timedelta(days=400)).isoformat(), "sender_tx_count_30d": 15,
        "sender_avg_amount_paise_30d": 60_000, "sender_tx_count_1h": 0,
        "receiver_account_created_at": (at - timedelta(days=700)).isoformat(), "paid_receiver_before": True,
        "receiver_distinct_senders_24h": 1,
    }
    return body | over


def scam(minutes: int) -> dict:
    return ctx(minutes, amount_paise=1_900_000, sender_balance_paise=2_000_000, paid_receiver_before=False,
               receiver_account_created_at=(T0 + timedelta(minutes=minutes) - timedelta(hours=2)).isoformat(),
               receiver_distinct_senders_24h=9)


def labels_file(tmp_path, n_fraud=12, n_legit=12):
    rows = [{"features": scam(i), "label": 1, "resolvedAt": (T0 + timedelta(hours=i)).isoformat()}
            for i in range(n_fraud)]
    rows += [{"features": ctx(i), "label": 0, "resolvedAt": (T0 + timedelta(hours=i, minutes=30)).isoformat()}
             for i in range(n_legit)]
    path = tmp_path / "labels.json"
    path.write_text(json.dumps({"rows": rows}))
    return path


@pytest.fixture
def model_dir(tmp_path):
    d = tmp_path / "model"
    d.mkdir()
    for f in ("model.json", "metrics.json"):
        shutil.copy2(MODEL_DIR / f, d / f)
    return d


@pytest.fixture(scope="module")
def small_synthetic():
    return generate(n=4000, seed=7)


def test_time_split_tests_on_the_newest_payments(small_synthetic):
    contexts, y = small_synthetic
    train, _, test, _ = time_split(contexts, y)
    assert len(test) == len(contexts) // 5
    assert max(c.created_at for c in train) <= min(c.created_at for c in test)


def test_feedback_split_holds_out_the_newest_verdicts_or_none_when_too_few():
    ctxs, y = list(range(20)), np.arange(20)
    tr, _, te, _ = retrain.split_feedback(ctxs, y)
    assert te == list(range(14, 20)) and tr == list(range(14))
    tr, _, te, _ = retrain.split_feedback(list(range(6)), np.arange(6))
    assert te == [] and len(tr) == 6


def scores(syn_pr, fb_pr=None, fb_loss=0.3):
    return {"synthetic": {"pr_auc": syn_pr},
            "feedback": None if fb_pr == "none" else {"pr_auc": fb_pr, "log_loss": fb_loss}}


def test_promotion_rule():
    assert retrain.decide(scores(0.88, 0.70), scores(0.885, 0.75))[0]           # better on both
    assert retrain.decide(scores(0.88, 0.70), scores(0.875, 0.75))[0]           # tiny synthetic dip is noise
    assert not retrain.decide(scores(0.88, 0.70), scores(0.85, 0.90))[0]        # clearly worse on synthetic
    assert not retrain.decide(scores(0.88, 0.70), scores(0.89, 0.60))[0]        # worse on real verdicts
    assert retrain.decide(scores(0.88, "none"), scores(0.88, "none"))[0]        # no held-out labels
    assert not retrain.decide(scores(0.88, None, 0.2), scores(0.88, None, 0.4))[0]  # one class: log loss


def test_dry_run_records_the_comparison_without_touching_the_live_model(tmp_path, model_dir, small_synthetic):
    before = (model_dir / "model.json").read_bytes()
    entry = retrain.run(labels_file(tmp_path), promote=False, model_dir=model_dir, synthetic=small_synthetic)

    assert entry["reviewer_labels"] == {"total": 24, "fraud": 12, "train": 17, "test": 7, "weight": 5.0}
    assert entry["challenger_scores"]["feedback"]["rows"] == 7
    assert not entry["promoted"]
    assert (model_dir / "model.json").read_bytes() == before
    assert json.loads((model_dir / "registry.json").read_text())[-1]["challenger"] == entry["challenger"]


def test_promotion_archives_the_champion_and_installs_the_challenger(tmp_path, model_dir, small_synthetic,
                                                                     monkeypatch):
    monkeypatch.setattr(retrain, "decide", lambda champ, chall: (True, ["forced for the test"]))
    old_version = json.loads((model_dir / "metrics.json").read_text())["model_version"]

    entry = retrain.run(labels_file(tmp_path), promote=True, model_dir=model_dir, synthetic=small_synthetic)

    assert entry["promoted"]
    assert (model_dir / "archive" / old_version / "model.json").exists()
    metrics = json.loads((model_dir / "metrics.json").read_text())
    assert metrics["model_version"] == entry["challenger"] and metrics["replaced"] == old_version
    assert metrics["rows"]["reviewer_labels"] == 24
