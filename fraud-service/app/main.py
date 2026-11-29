from fastapi import FastAPI

from app.features import TransactionContext
from app.model import FraudModel
from app.report import ReportRequest, write_report
from app.rings import RingRequest, find_rings

app = FastAPI(title="UPI Guard fraud service")
model = FraudModel()


@app.get("/health")
def health() -> dict:
    return {"status": "ok", "model_version": model.version}


@app.post("/score")
def score(ctx: TransactionContext) -> dict:
    return model.score(ctx)


@app.post("/rings")
def rings(req: RingRequest) -> dict:
    return {"rings": find_rings(req.edges)}


@app.post("/report")
def report(req: ReportRequest) -> dict:
    return write_report(req)
