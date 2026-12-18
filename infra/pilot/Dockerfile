FROM python:3.12-slim
WORKDIR /app
COPY services/api/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && useradd -u 10001 -M pilot && mkdir /data && chown pilot /data
COPY services/api/portraitcoach_api ./portraitcoach_api
COPY services/worker/portraitcoach_worker ./portraitcoach_worker
USER pilot
ENV PYTHONDONTWRITEBYTECODE=1
CMD ["python","-m","uvicorn","portraitcoach_api.app:create_app","--factory","--host","0.0.0.0","--port","8000","--no-access-log"]
