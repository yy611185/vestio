FROM python:3.13-slim
WORKDIR /srv/mcp
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY server.py .
USER 65534:65534
EXPOSE 8001
HEALTHCHECK --interval=30s --timeout=5s CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8001/health',timeout=3)"]
CMD ["python", "server.py", "--transport", "http", "--host", "0.0.0.0"]
