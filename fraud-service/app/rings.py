"""Money-mule ring detection on the transaction graph.

The pattern (from RBI/NPCI mule advisories): many victims pay a few "mule" accounts, each mule quickly
forwards most of the money on, and several mules feed the same "collector" account that cashes out.

Graph: one node per wallet, one directed edge per sender->receiver pair (amounts summed).
  1. A mule is an account that received from >= MIN_SENDERS different wallets and passed on
     >= MIN_PASS_THROUGH of what it received.
  2. Mules that pay the same account, or pay each other, belong to the same ring
     (connected components of a small "mule graph").
  3. A ring needs >= 2 mules. Accounts that receive from >= 2 of its mules are its collectors.
"""
import hashlib
from datetime import datetime

import networkx as nx
from pydantic import BaseModel, Field

MIN_SENDERS = 3
MIN_PASS_THROUGH = 0.7
MIN_MULES = 2


class Edge(BaseModel):
    tx_id: str
    sender: int  # wallet IDs only: no names or emails leave the payment service
    receiver: int
    amount_paise: int = Field(gt=0)
    created_at: datetime


class RingRequest(BaseModel):
    edges: list[Edge] = Field(max_length=200_000)


def find_rings(edges: list[Edge]) -> list[dict]:
    g = nx.DiGraph()
    for e in edges:
        if g.has_edge(e.sender, e.receiver):
            d = g[e.sender][e.receiver]
            d["amount"] += e.amount_paise
            d["tx_ids"].append(e.tx_id)
            d["first"] = min(d["first"], e.created_at)
        else:
            g.add_edge(e.sender, e.receiver, amount=e.amount_paise, tx_ids=[e.tx_id], first=e.created_at)

    def inflow(n):
        return sum(d["amount"] for _, _, d in g.in_edges(n, data=True))

    def outflow(n):
        return sum(d["amount"] for _, _, d in g.out_edges(n, data=True))

    mules = {
        n for n in g.nodes
        if g.in_degree(n) >= MIN_SENDERS and inflow(n) > 0 and outflow(n) >= MIN_PASS_THROUGH * inflow(n)
    }

    # Link mules that share a downstream account or pay each other directly.
    mule_graph = nx.Graph()
    mule_graph.add_nodes_from(mules)
    for n in g.nodes:
        feeding = [m for m in g.predecessors(n) if m in mules]
        for a, b in zip(feeding, feeding[1:]):
            mule_graph.add_edge(a, b)
    for a, b in g.edges:
        if a in mules and b in mules:
            mule_graph.add_edge(a, b)

    rings = []
    for component in nx.connected_components(mule_graph):
        if len(component) < MIN_MULES:
            continue
        ring_mules = sorted(component)
        collectors = sorted(
            n for n in g.nodes
            if n not in component and sum(1 for m in g.predecessors(n) if m in component) >= 2
        )
        victims = sorted({s for m in ring_mules for s in g.predecessors(m)} - component)

        mule_stats = []
        for m in ring_mules:
            first_in = min(d["first"] for _, _, d in g.in_edges(m, data=True))
            first_out = min(d["first"] for _, _, d in g.out_edges(m, data=True))
            mule_stats.append({
                "wallet": m,
                "distinct_senders": g.in_degree(m),
                "received_paise": inflow(m),
                "forwarded_paise": outflow(m),
                "hours_to_first_forward": round(max((first_out - first_in).total_seconds(), 0) / 3600, 1),
            })

        involved = component | set(collectors)
        tx_ids = sorted({t for a, b, d in g.edges(data=True)
                         if a in involved or b in involved for t in d["tx_ids"]})
        to_collectors = sum(g[m][c]["amount"] for m in ring_mules for c in collectors if g.has_edge(m, c))

        # Victims change as the ring keeps operating; the core (mules + collectors) identifies it.
        core = ",".join(map(str, ring_mules)) + "|" + ",".join(map(str, collectors))
        rings.append({
            "fingerprint": hashlib.sha256(core.encode()).hexdigest()[:32],
            "score": _ring_score(mule_stats, collectors, victims),
            "mules": mule_stats,
            "collectors": collectors,
            "victims": victims,
            "paise_to_collectors": to_collectors,
            "tx_ids": tx_ids,
        })
    return sorted(rings, key=lambda r: r["score"], reverse=True)


def _ring_score(mule_stats: list[dict], collectors: list[int], victims: list[int]) -> float:
    """A 0-1 priority for the review queue, not a probability: bigger, faster, more funnelled = higher."""
    fast = sum(1 for m in mule_stats if m["hours_to_first_forward"] <= 24) / len(mule_stats)
    size = min(len(victims) / 20, 1.0)
    funnel = 1.0 if collectors else 0.5
    return round(0.4 * fast + 0.3 * size + 0.3 * funnel, 3)
