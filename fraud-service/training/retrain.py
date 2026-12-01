"""Retrains the fraud model with reviewers' decisions and promotes it only if it is at least as good.

    python -m training.retrain --labels labels.json            # compare only (dry run)
    python -m training.retrain --labels labels.json --promote  # also replace the live model if it wins

labels.json comes from the backend (scripts/export_labels.py, or GET /api/admin/training-labels): the features
each payment was scored on, plus the reviewer's verdict (1 = confirmed fraud, 0 = cleared).

Champion/challenger:
  * champion   = the model in model/ that is live now
  * challenger = trained on the synthetic data's training part + the older 70% of reviewer labels,
                 with each reviewer label weighted LABEL_WEIGHT times (a real verdict is worth more than a
                 synthetic row)
Both are tested on the same data they have never seen: the newest 20% of synthetic payments, and the newest
30% of reviewer labels (by when the case was resolved). The challenger is promoted only if it is not worse on
either. Every run is appended to model/registry.json; a replaced champion is kept in model/archive/<version>/.
The fraud service loads the model at startup, so restart it after a promotion.
"""
import argparse
import json
import shutil
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
import xgboost as xgb

from app.features import TransactionContext
from app.model import MODEL_DIR
from training.generate_data import generate
from training.train import evaluate, fit, matrix, mean_abs_shap, new_version, time_split

LABEL_WEIGHT = 5.0          # one reviewer verdict counts as this many synthetic rows
FEEDBACK_TEST_SHARE = 0.3   # newest share of reviewer labels held out for testing
MIN_FEEDBACK_TEST = 5       # fewer labels than this: all go to training, judged on synthetic data only
PR_AUC_TOLERANCE = 0.01     # how much worse on synthetic data still counts as "not worse" (noise)


def load_labels(path: Path) -> tuple[list[TransactionContext], np.ndarray]:
    """Reads the backend's export, oldest verdict first."""
    data = json.loads(path.read_text(encoding="utf-8"))
    rows = sorted(data.get("rows", data if isinstance(data, list) else []),
                  key=lambda r: r.get("resolvedAt") or "")
    contexts = [TransactionContext(**r["features"]) for r in rows]
    return contexts, np.array([int(r["label"]) for r in rows], dtype=int)


def split_feedback(contexts, y, test_share=FEEDBACK_TEST_SHARE, min_test=MIN_FEEDBACK_TEST):
    """Older labels to train on, newest ones to test on (none if there are too few to say anything)."""
    n_test = int(round(len(y) * test_share))
    if n_test < min_test:
        return contexts, y, [], np.array([], dtype=int)
    cut = len(y) - n_test
    return contexts[:cut], y[:cut], contexts[cut:], y[cut:]


def decide(champion: dict, challenger: dict) -> tuple[bool, list[str]]:
    """Promote only if the challenger is not worse on synthetic data and not worse on real reviewer labels."""
    reasons, ok = [], True
    c_syn, n_syn = champion["synthetic"]["pr_auc"], challenger["synthetic"]["pr_auc"]
    if n_syn < c_syn - PR_AUC_TOLERANCE:
        ok = False
        reasons.append(f"worse on synthetic test data: PR-AUC {n_syn} vs {c_syn}")
    else:
        reasons.append(f"synthetic PR-AUC {n_syn} vs champion {c_syn} (tolerance {PR_AUC_TOLERANCE})")

    c_fb, n_fb = champion.get("feedback"), challenger.get("feedback")
    if not n_fb:
        reasons.append("too few reviewer labels to test on; judged on synthetic data only")
    elif n_fb["pr_auc"] is not None and c_fb["pr_auc"] is not None:
        # Both classes present: ranking quality on real verdicts.
        if n_fb["pr_auc"] < c_fb["pr_auc"]:
            ok = False
            reasons.append(f"worse on reviewer labels: PR-AUC {n_fb['pr_auc']} vs {c_fb['pr_auc']}")
        else:
            reasons.append(f"reviewer-label PR-AUC {n_fb['pr_auc']} vs champion {c_fb['pr_auc']}")
    else:
        # Only one class in the held-out labels: compare how close the probabilities are to the verdicts.
        if n_fb["log_loss"] > c_fb["log_loss"]:
            ok = False
            reasons.append(f"worse on reviewer labels: log loss {n_fb['log_loss']} vs {c_fb['log_loss']}")
        else:
            reasons.append(f"reviewer-label log loss {n_fb['log_loss']} vs champion {c_fb['log_loss']}")
    return ok, reasons


def run(labels_path: Path, promote: bool, model_dir: Path = MODEL_DIR, synthetic=None) -> dict:
    syn_ctx, syn_y = synthetic if synthetic is not None else generate()
    syn_train, syn_y_train, syn_test, syn_y_test = time_split(syn_ctx, syn_y)
    fb_ctx, fb_y = load_labels(labels_path)
    fb_train, fb_y_train, fb_test, fb_y_test = split_feedback(fb_ctx, fb_y)

    X_train = matrix(syn_train + fb_train)
    y_train = np.concatenate([syn_y_train, fb_y_train]).astype(int)
    weights = np.concatenate([np.ones(len(syn_y_train)), np.full(len(fb_y_train), LABEL_WEIGHT)])
    challenger = fit(X_train, y_train, sample_weight=weights)

    champion = xgb.Booster()
    champion.load_model(model_dir / "model.json")
    champion_version = json.loads((model_dir / "metrics.json").read_text())["model_version"]

    X_syn_test = matrix(syn_test)
    X_fb_test = matrix(fb_test) if fb_test else None

    def scores(booster):
        return {"synthetic": evaluate(booster, X_syn_test, syn_y_test),
                "feedback": evaluate(booster, X_fb_test, fb_y_test) if X_fb_test is not None else None}

    champ_scores, chall_scores = scores(champion), scores(challenger)
    promoted, reasons = decide(champ_scores, chall_scores)
    version = new_version()
    entry = {
        "run_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "challenger": version,
        "champion": champion_version,
        "reviewer_labels": {"total": int(len(fb_y)), "fraud": int(fb_y.sum()),
                            "train": int(len(fb_y_train)), "test": int(len(fb_y_test)),
                            "weight": LABEL_WEIGHT},
        "champion_scores": champ_scores,
        "challenger_scores": chall_scores,
        "passes": promoted,
        "promoted": promoted and promote,
        "reasons": reasons,
    }

    if promoted and promote:
        archive = model_dir / "archive" / champion_version
        archive.mkdir(parents=True, exist_ok=True)
        shutil.copy2(model_dir / "model.json", archive / "model.json")
        shutil.copy2(model_dir / "metrics.json", archive / "metrics.json")
        syn = chall_scores["synthetic"]
        metrics = {
            "model_version": version,
            "split": "time: oldest 80% train, newest 20% test; plus reviewer labels (see registry.json)",
            "rows": {"train": int(len(y_train)), "test": syn["rows"],
                     "fraud_rate": round(float(syn_y.mean()), 4), "reviewer_labels": int(len(fb_y))},
            "roc_auc": syn["roc_auc"],
            "pr_auc": syn["pr_auc"],
            "at_review_threshold": syn["at_review_threshold"],
            "at_block_threshold": syn["at_block_threshold"],
            "reviewer_label_test": chall_scores["feedback"],
            "mean_abs_shap": mean_abs_shap(challenger, X_syn_test),
            "replaced": champion_version,
        }
        challenger.save_model(model_dir / "model.json")
        (model_dir / "metrics.json").write_text(json.dumps(metrics, indent=2))

    registry = model_dir / "registry.json"
    history = json.loads(registry.read_text()) if registry.exists() else []
    history.append(entry)
    registry.write_text(json.dumps(history, indent=2))
    return entry


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--labels", type=Path, required=True, help="JSON from GET /api/admin/training-labels")
    ap.add_argument("--promote", action="store_true", help="replace the live model if the challenger wins")
    args = ap.parse_args()

    e = run(args.labels, args.promote)
    rl = e["reviewer_labels"]
    print(f"Reviewer labels: {rl['total']} ({rl['fraud']} fraud), {rl['train']} to train, {rl['test']} to test")
    print(f"{'':24}{'champion ' + e['champion']:>28}{'challenger ' + e['challenger']:>30}")
    for part in ("synthetic", "feedback"):
        c, n = e["champion_scores"][part], e["challenger_scores"][part]
        if c is None:
            continue
        for key in ("pr_auc", "log_loss"):
            print(f"{part + ' ' + key:24}{str(c[key]):>28}{str(n[key]):>30}")
        for t in ("at_review_threshold", "at_block_threshold"):
            print(f"{part + ' recall@' + str(c[t]['threshold']):24}{str(c[t]['recall'] if c[t]['recall'] is not None else 'n/a (no fraud)'):>28}"
                  f"{str(n[t]['recall'] if n[t]['recall'] is not None else 'n/a (no fraud)'):>30}")
            print(f"{part + ' flagged@' + str(c[t]['threshold']):24}{c[t]['flagged_share']:>28}{n[t]['flagged_share']:>30}")
    print("\n".join("  - " + r for r in e["reasons"]))
    if e["promoted"]:
        print(f"PROMOTED: {e['challenger']} is now live (old model kept in model/archive/{e['champion']}). "
              "Restart the fraud service to load it.")
    elif e["passes"]:
        print("Challenger passes. Run again with --promote to make it live.")
    else:
        print("NOT promoted: the champion stays live.")


if __name__ == "__main__":
    main()
