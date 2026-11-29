"""Loads the trained XGBoost model, scores a payment and explains the score with SHAP values."""
import json
import math
from pathlib import Path

import numpy as np
import xgboost as xgb

from app.features import FEATURES, TransactionContext, describe, to_features

MODEL_DIR = Path(__file__).resolve().parent.parent / "model"

# Score cut-offs. Train.py reports precision and recall at these values on the test set.
REVIEW_AT = 0.50
BLOCK_AT = 0.90


def decide(score: float) -> str:
    if score >= BLOCK_AT:
        return "BLOCK"
    if score >= REVIEW_AT:
        return "REVIEW"
    return "ALLOW"


class FraudModel:
    def __init__(self, model_dir: Path = MODEL_DIR):
        self.booster = xgb.Booster()
        self.booster.load_model(model_dir / "model.json")
        self.version = json.loads((model_dir / "metrics.json").read_text())["model_version"]

    def score(self, ctx: TransactionContext, top_k: int = 3) -> dict:
        x = np.array([to_features(ctx)], dtype=float)
        dm = xgb.DMatrix(x, feature_names=FEATURES)

        # pred_contribs=True runs TreeSHAP (the algorithm behind shap.TreeExplainer) inside XGBoost.
        # It returns one SHAP value per feature plus a final bias column, all in log-odds.
        # They add up exactly to the model's raw output, so the explanation matches the score.
        contribs = self.booster.predict(dm, pred_contribs=True)[0]
        shap_values, base = contribs[:-1], contribs[-1]
        score = 1 / (1 + math.exp(-(base + shap_values.sum())))

        # Reasons = the features that pushed this payment most towards "fraud".
        order = np.argsort(-shap_values)
        reasons = [
            {
                "feature": FEATURES[i],
                "value": None if math.isnan(x[0, i]) else round(float(x[0, i]), 3),
                "impact": round(float(shap_values[i]), 4),
                "message": describe(FEATURES[i], float(x[0, i])),
            }
            for i in order[:top_k]
            if shap_values[i] > 0
        ]
        return {
            "score": round(score, 4),
            "decision": decide(score),
            "reasons": reasons,
            "model_version": self.version,
        }
