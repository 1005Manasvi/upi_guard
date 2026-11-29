from datetime import datetime, timedelta, timezone

from fastapi.testclient import TestClient

from app import report
from app.main import app

client = TestClient(app)
T0 = datetime(2026, 11, 30, 8, 0, tzinfo=timezone.utc)
_n = 0


def edge(sender, receiver, rupees, hours=0.0):
    global _n
    _n += 1
    return {"tx_id": f"tx{_n}", "sender": sender, "receiver": receiver,
            "amount_paise": rupees * 100, "created_at": (T0 + timedelta(hours=hours)).isoformat()}


def mule_ring_edges():
    # Victims 1-8 pay mules 100 and 101; both forward ~90% to collector 200 within hours.
    edges = [edge(v, 100, 5_000, v * 0.5) for v in range(1, 5)]
    edges += [edge(v, 101, 5_000, v * 0.5) for v in range(5, 9)]
    edges += [edge(100, 200, 18_000, 3), edge(101, 200, 18_000, 5)]
    return edges


def normal_edges():
    # A shop (300) gets many customers but keeps the money; friends pay each other.
    edges = [edge(c, 300, 400, c) for c in range(400, 410)]
    edges += [edge(500, 501, 1_000), edge(501, 500, 300), edge(502, 500, 200)]
    return edges


def test_finds_mule_ring_with_roles():
    rings = client.post("/rings", json={"edges": mule_ring_edges() + normal_edges()}).json()["rings"]
    assert len(rings) == 1
    ring = rings[0]
    assert [m["wallet"] for m in ring["mules"]] == [100, 101]
    assert ring["collectors"] == [200]
    assert ring["victims"] == list(range(1, 9))
    assert ring["paise_to_collectors"] == 36_000_00
    assert len(ring["tx_ids"]) == 10
    assert 0 < ring["score"] <= 1


def test_shop_that_keeps_money_is_not_a_mule():
    assert client.post("/rings", json={"edges": normal_edges()}).json()["rings"] == []


def test_fingerprint_ignores_new_victims():
    first = client.post("/rings", json={"edges": mule_ring_edges()}).json()["rings"][0]
    more = mule_ring_edges() + [edge(9, 100, 5_000, 6), edge(100, 200, 4_500, 7)]
    second = client.post("/rings", json={"edges": more}).json()["rings"][0]
    assert first["fingerprint"] == second["fingerprint"]


def test_report_falls_back_to_template_without_llm(monkeypatch):
    class NoCredentialsClient:  # what the real SDK does when no API key or profile is configured
        def __init__(self, **_):
            self.beta = self
            self.messages = self

        def create(self, **_):
            raise TypeError("Could not resolve authentication method.")
    monkeypatch.setattr(report.anthropic, "Anthropic", NoCredentialsClient)

    ring = client.post("/rings", json={"edges": mule_ring_edges()}).json()["rings"][0]
    r = client.post("/report", json={"kind": "RING", "facts": ring}).json()
    assert r["generated_by"] == "template"
    assert "## Summary" in r["report"] and "₹36,000.00" in r["report"]
