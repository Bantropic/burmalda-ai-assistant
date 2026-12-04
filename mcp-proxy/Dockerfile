FROM python:3.11-slim

ARG DOCKER_VERSION=27.5.1
RUN apt-get update && apt-get install -y --no-install-recommends curl && \
    curl -fsSL https://download.docker.com/linux/static/stable/x86_64/docker-${DOCKER_VERSION}.tgz \
      | tar -xz -C /usr/local/bin --strip-components=1 docker/docker && \
    rm -rf /var/lib/apt/lists/*

RUN pip install --no-cache-dir \
    "fastapi==0.115.6" \
    "starlette==0.41.3" \
    "uvicorn==0.32.1" \
    "httpx==0.28.1"

COPY server.py /app/server.py
WORKDIR /app

EXPOSE 8090

CMD ["uvicorn", "server:app", "--host", "0.0.0.0", "--port", "8090"]