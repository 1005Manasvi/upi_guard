"""Trains the fraud model and writes model/model.json and model/metrics.json.

Run from fraud-service/:  python -m training.train
"""
import json
from datetime import datetime, timezone

import numpy as np
import xgboost as xgb
from sklearn.metrics import average_precision_score, precision_score, recall_score, roc_auc_score
from sklearn.model_selection import train_test_split

from app.features import FEATURES, to_features
from app.model import BLOCK_AT, MODEL_DIR, REVIEW_AT
from training.generate_data import generate


def main() -> None:
    contexts, y = generate()
    X = np.array([to_features(c) for c in contexts], dtype=float)
    X_train, X_test, y_train, y_test = train_test_split(X, y, test_size=0.2, stratify=y, random_state=42)

    # No scale_pos_weight: re-weighting the rare class would push scores up and break the
    # meaning of "0.9 = 90% likely fraud" that the REVIEW/BLOCK thresholds rely on.
    model = xgb.XGBClassifier(
        n_estimators=300, max_depth=4, learning_rate=0.08,
        subsample=0.9, colsample_bytree=0.9, eval_metric="aucpr", random_state=42,
    )
    model.fit(X_train, y_train)

    p = model.predict_proba(X_test)[:, 1]
    booster = model.get_booster()
    booster.feature_names = FEATURES
    shap = booster.predict(xgb.DMatrix(X_test, feature_names=FEATURES), pred_contribs=True)[:, :-1]

    metrics = {
        "model_version": datetime.now(timezone.utc).strftime("xgb-%Y%m%d-%H%M"),
        "rows": {"train": len(y_train), "test": len(y_test), "fraud_rate": round(float(y.mean()), 4)},
        # On 3% fraud, accuracy is meaningless (always "legit" = 97%). PR-AUC is the honest metric.
        "roc_auc": round(roc_auc_score(y_test, p), 4),
        "pr_auc": round(average_precision_score(y_test, p), 4),
        "at_review_threshold": _at(y_test, p, REVIEW_AT),
        "at_block_threshold": _at(y_test, p, BLOCK_AT),
        "mean_abs_shap": dict(sorted(
            ((f, round(float(v), 4)) for f, v in zip(FEATURES, np.abs(shap).mean(axis=0))),
            key=lambda kv: -kv[1])),
    }
    MODEL_DIR.mkdir(exist_ok=True)
    booster.save_model(MODEL_DIR / "model.json")
    (MODEL_DIR / "metrics.json").write_text(json.dumps(metrics, indent=2))
    print(json.dumps(metrics, indent=2))


def _at(y, p, threshold):
    flagged = p >= threshold
    return {
        "threshold": threshold,
        "precision": round(precision_score(y, flagged, zero_division=0), 4),
        "recall": round(recall_score(y, flagged), 4),
        "flagged_share": round(float(flagged.mean()), 4),
    }


if __name__ == "__main__":
    main()
