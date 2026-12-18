FROM python:3.13-slim
WORKDIR /service
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && useradd -r -u 10001 ledger
COPY ledger ./ledger
COPY scripts ./scripts
ARG APP_VERSION=dev
ENV APP_VERSION=$APP_VERSION
USER 10001
CMD ["python","-m","uvicorn","ledger.main:app","--host","0.0.0.0","--port","8000","--proxy-headers","--limit-concurrency","64","--timeout-keep-alive","5"]
