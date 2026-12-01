"""Trains the fraud model and writes model/model.json and model/metrics.json.

Run from fraud-service/:  python -m training.train

The test set is the newest 20% of payments, not a random 20%: a model is always used on payments that happen
after the ones it learned from, so that is the honest way to measure it (a random split lets the model peek at
the "future"). training/retrain.py reuses these pieces to retrain with reviewers' labels.
"""
import json
from datetime import datetime, timezone

import numpy as np
import xgboost as xgb
from sklearn.metrics import average_precision_score, log_loss, precision_score, recall_score, roc_auc_score

from app.features import FEATURES, TransactionContext, to_features
from app.model import BLOCK_AT, MODEL_DIR, REVIEW_AT
from training.generate_data import generate

TEST_SHARE = 0.2


def time_split(contexts: list[TransactionContext], y: np.ndarray, test_share: float = TEST_SHARE):
    """Oldest (1 - test_share) of payments to train on, newest test_share to test on."""
    order = np.argsort([c.created_at.timestamp() for c in contexts], kind="stable")
    cut = int(len(order) * (1 - test_share))
    train, test = order[:cut], order[cut:]
    return [contexts[i] for i in train], y[train], [contexts[i] for i in test], y[test]


def matrix(contexts: list[TransactionContext]) -> np.ndarray:
    return np.array([to_features(c) for c in contexts], dtype=float)


def fit(X: np.ndarray, y: np.ndarray, sample_weight: np.ndarray | None = None) -> xgb.Booster:
    # No scale_pos_weight: re-weighting the rare class would push scores up and break the
    # meaning of "0.9 = 90% likely fraud" that the REVIEW/BLOCK thresholds rely on.
    model = xgb.XGBClassifier(
        n_estimators=300, max_depth=4, learning_rate=0.08,
        subsample=0.9, colsample_bytree=0.9, eval_metric="aucpr", random_state=42,
    )
    model.fit(X, y, sample_weight=sample_weight)
    booster = model.get_booster()
    booster.feature_names = FEATURES
    return booster


def predict(booster: xgb.Booster, X: np.ndarray) -> np.ndarray:
    return booster.predict(xgb.DMatrix(X, feature_names=FEATURES))


def evaluate(booster: xgb.Booster, X: np.ndarray, y: np.ndarray) -> dict:
    """Metrics on one test set. On ~3% fraud, accuracy is meaningless ("always legit" = 97%); PR-AUC is honest."""
    p = predict(booster, X)
    both_classes = 0 < y.sum() < len(y)
    return {
        "rows": int(len(y)),
        "fraud": int(y.sum()),
        "pr_auc": round(float(average_precision_score(y, p)), 4) if both_classes else None,
        "roc_auc": round(float(roc_auc_score(y, p)), 4) if both_classes else None,
        "log_loss": round(float(log_loss(y, p, labels=[0, 1])), 4),
        "at_review_threshold": _at(y, p, REVIEW_AT),
        "at_block_threshold": _at(y, p, BLOCK_AT),
    }


def mean_abs_shap(booster: xgb.Booster, X: np.ndarray) -> dict:
    shap = booster.predict(xgb.DMatrix(X, feature_names=FEATURES), pred_contribs=True)[:, :-1]
    return dict(sorted(((f, round(float(v), 4)) for f, v in zip(FEATURES, np.abs(shap).mean(axis=0))),
                       key=lambda kv: -kv[1]))


def new_version() -> str:
    return datetime.now(timezone.utc).strftime("xgb-%Y%m%d-%H%M")


def main() -> None:
    contexts, y = generate()
    train_ctx, y_train, test_ctx, y_test = time_split(contexts, y)
    X_train, X_test = matrix(train_ctx), matrix(test_ctx)
    booster = fit(X_train, y_train)

    test = evaluate(booster, X_test, y_test)
    metrics = {
        "model_version": new_version(),
        "split": "time: oldest 80% train, newest 20% test",
        "rows": {"train": len(y_train), "test": len(y_test), "fraud_rate": round(float(y.mean()), 4)},
        "roc_auc": test["roc_auc"],
        "pr_auc": test["pr_auc"],
        "at_review_threshold": test["at_review_threshold"],
        "at_block_threshold": test["at_block_threshold"],
        "mean_abs_shap": mean_abs_shap(booster, X_test),
    }
    MODEL_DIR.mkdir(exist_ok=True)
    booster.save_model(MODEL_DIR / "model.json")
    (MODEL_DIR / "metrics.json").write_text(json.dumps(metrics, indent=2))
    print(json.dumps(metrics, indent=2))


def _at(y, p, threshold):
    flagged = p >= threshold
    has_fraud, any_flagged = bool(y.sum()), bool(flagged.any())
    return {
        "threshold": threshold,
        # None (not 0) when undefined: no flagged rows for precision, no fraud rows for recall.
        "precision": round(float(precision_score(y, flagged)), 4) if any_flagged else None,
        "recall": round(float(recall_score(y, flagged)), 4) if has_fraud else None,
        "flagged_share": round(float(flagged.mean()), 4),
    }


if __name__ == "__main__":
    main()
