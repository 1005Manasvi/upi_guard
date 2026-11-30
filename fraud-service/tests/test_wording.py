from app.features import describe
from app.report import ReportRequest, template_report


def test_reason_sentences_use_singular_for_one():
    assert describe("sender_tx_count_30d", 1) == "Sender made 1 payment in the last 30 days"
    assert describe("sender_tx_count_30d", 7) == "Sender made 7 payments in the last 30 days"
    assert describe("sender_account_age_days", 1) == "Sender account is 1 day old"
    assert describe("sender_tx_count_1h", 1) == "Sender tried 1 other payment in the last hour"
    assert describe("receiver_distinct_senders_24h", 1) == "Receiver got money from 1 person in 24 hours"
    assert describe("receiver_distinct_senders_24h", 15) == "Receiver got money from 15 different people in 24 hours"
    assert describe("receiver_account_age_days", 0.4) == "Receiver account is 0.4 days old"
    assert describe("receiver_account_age_days", 30) == "Receiver account is 30 days old"


def ring_report(collectors, mules=2, victims=8):
    return template_report(ReportRequest(kind="RING", facts={
        "mules": [{"wallet": w, "distinct_senders": 4, "received_paise": 1_200_000, "forwarded_paise": 900_000,
                   "hours_to_first_forward": 0.0} for w in range(100, 100 + mules)],
        "victims": list(range(victims)),
        "collectors": collectors,
        "paise_to_collectors": 1_800_000,
    }))


def test_ring_report_lists_collector_wallets_in_words():
    assert "to collector wallet 8." in ring_report([8])
    assert "to collector wallets 8, 9 and 12." in ring_report([8, 9, 12])
    assert "[" not in ring_report([8]).split("## Evidence")[0]
    assert ring_report([8], mules=1, victims=1).startswith(
        "## Summary\n1 suspected mule account received money from 1 wallet")
