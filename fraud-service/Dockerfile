FROM python:3.12.8-slim
# XGBoost needs the OpenMP runtime.
RUN apt-get update && apt-get install -y --no-install-recommends libgomp1 && rm -rf /var/lib/apt/lists/*
RUN useradd --system --create-home app
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
COPY requirements.txt .
# On Linux, the "xgboost" package bundles CUDA and NVIDIA's NCCL (~650 MB) for GPU training.
# Serving runs on CPU, so install the same version of the CPU-only build instead.
RUN sed 's/^xgboost==/xgboost-cpu==/' requirements.txt > /tmp/requirements.txt \
    && pip install --no-cache-dir -r /tmp/requirements.txt
# Only what serving needs: the API code and the trained model (not training data or tests).
COPY app ./app
COPY model ./model
USER app
EXPOSE 8000
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "2"]
