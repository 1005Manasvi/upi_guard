"""Turns the raw transaction context sent by payment-service into model features.

The same function is used to build the training set and to score live payments,
so the model never sees features computed two different ways (no train/serve skew).
"""
import math
from datetime import datetime, timedelta, timezone

from pydantic import BaseModel, Field

IST = timezone(timedelta(hours=5, minutes=30))


class TransactionContext(BaseModel):
    """What payment-service knows about a payment at the moment it is requested."""
    amount_paise: int = Field(gt=0)
    created_at: datetime
    sender_balance_paise: int = Field(ge=0)
    sender_account_created_at: datetime
    sender_tx_count_30d: int = Field(ge=0)
    sender_avg_amount_paise_30d: float = Field(ge=0)  # 0 when the sender has no history
    sender_tx_count_1h: int = Field(ge=0)              # attempts in the last hour, blocked ones included
    receiver_account_created_at: datetime
    paid_receiver_before: bool
    receiver_distinct_senders_24h: int = Field(ge=0)


FEATURES = [
    "amount_rupees",
    "amount_vs_avg",
    "balance_used_ratio",
    "hour_ist",
    "sender_account_age_days",
    "sender_tx_count_30d",
    "sender_tx_count_1h",
    "new_receiver",
    "receiver_account_age_days",
    "receiver_distinct_senders_24h",
]


def _utc(dt: datetime) -> datetime:
    return dt.replace(tzinfo=timezone.utc) if dt.tzinfo is None else dt


def _age_days(created: datetime, now: datetime) -> float:
    return max((_utc(now) - _utc(created)).total_seconds() / 86400, 0.0)


def to_features(ctx: TransactionContext) -> list[float]:
    amount = ctx.amount_paise
    return [
        amount / 100,
        # NaN = "no history". XGBoost treats NaN as missing and learns which way to send it,
        # which is more honest than inventing a default ratio.
        amount / ctx.sender_avg_amount_paise_30d if ctx.sender_avg_amount_paise_30d > 0 else math.nan,
        min(amount / ctx.sender_balance_paise, 1.0) if ctx.sender_balance_paise > 0 else 1.0,
        float(_utc(ctx.created_at).astimezone(IST).hour),
        _age_days(ctx.sender_account_created_at, ctx.created_at),
        float(ctx.sender_tx_count_30d),
        float(ctx.sender_tx_count_1h),
        0.0 if ctx.paid_receiver_before else 1.0,
        _age_days(ctx.receiver_account_created_at, ctx.created_at),
        float(ctx.receiver_distinct_senders_24h),
    ]


def _count(value: float, one: str, many: str) -> str:
    """'1 payment', '3 payments': the number rounded the way it is shown, with the matching word."""
    n = round(value)
    return f"{n} {one if n == 1 else many}"


def describe(feature: str, value: float) -> str:
    """Plain-English sentence for one feature value, shown to a reviewer."""
    if math.isnan(value):
        return "Sender has no payment history in the last 30 days"
    return {
        "amount_rupees": lambda v: f"Amount is ₹{v:,.0f}",
        "amount_vs_avg": lambda v: f"Amount is {v:.1f}x the sender's 30-day average",
        "balance_used_ratio": lambda v: f"Payment uses {v:.0%} of the wallet balance",
        "hour_ist": lambda v: f"Sent at {int(v):02d}:00 IST",
        "sender_account_age_days": lambda v: f"Sender account is {_count(v, 'day', 'days')} old",
        "sender_tx_count_30d": lambda v: f"Sender made {_count(v, 'payment', 'payments')} in the last 30 days",
        "sender_tx_count_1h": lambda v: f"Sender tried {_count(v, 'other payment', 'other payments')} in the last hour",
        "new_receiver": lambda v: "First payment to this receiver" if v else "Sender has paid this receiver before",
        "receiver_account_age_days": lambda v: (f"Receiver account is {v:.1f} days old" if v < 2
                                                else f"Receiver account is {_count(v, 'day', 'days')} old"),
        "receiver_distinct_senders_24h": lambda v: (f"Receiver got money from {_count(v, 'person', 'different people')}"
                                                    " in 24 hours"),
    }[feature](value)
