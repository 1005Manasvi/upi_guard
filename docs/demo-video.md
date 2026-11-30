# Demo video script (about 3 minutes)

Before recording: `docker compose up -d --build`, open http://localhost:3000, and have a terminal ready in the repo root. Record at 1080p; zoom the browser to 125% so text is readable.

| # | Time | Show | Say |
|---|---|---|---|
| 1 | 0:00–0:15 | README top: architecture line and the phases table | "UPI Guard is a UPI-style payment app where every payment is scored by an explainable fraud model, and a graph scan finds money-mule rings." |
| 2 | 0:15–0:30 | Terminal: `docker compose ps` (all healthy) | "One command starts five containers: Postgres, the Python fraud service, the Spring Boot backend, and nginx serving React." |
| 3 | 0:30–1:00 | Browser: register Asha and Bala, top up Asha, pay Bala ₹250 | "Money is stored in paise, transfers are atomic, and an idempotency key means a double-click never pays twice." |
| 4 | 1:00–1:30 | Terminal: `python scripts/demo.py --api http://localhost:3000/api --admin-email ... --admin-password ...` | "The demo script plays three stories: normal payments, a scam that drains an account into a brand-new one, and a mule ring forwarding money in small chunks." |
| 5 | 1:30–2:15 | Browser: log in as admin → queue → open the BLOCK case → SHAP bars | "The model blocked this one. These are its SHAP reasons: they add up exactly to the score, so a reviewer sees why." |
| 6 | 2:15–2:45 | Open the ring case → wallets → mules → collectors view → Generate report | "No single payment in the ring looked suspicious; the graph scan found it. Claude writes the report from computed facts only and never decides: a human resolves the case." Resolve as Confirmed fraud. |
| 7 | 2:45–3:00 | Terminal: `python scripts/bench.py` result lines (latency and the 429s) | "Payments take about N milliseconds end to end including scoring, and token-bucket rate limits stop password guessing and wallet draining." |

Upload as unlisted on YouTube (or a GitHub release asset) and put the link at the top of the README.
