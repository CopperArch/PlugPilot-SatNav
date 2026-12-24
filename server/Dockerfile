FROM python:3.13-alpine
COPY reports.py /app/reports.py
RUN adduser -D -u 1000 app && mkdir /data && chown app /data
USER app
ENV DATA=/data PORT=8790 PYTHONUNBUFFERED=1
HEALTHCHECK --interval=60s CMD wget -qO- http://127.0.0.1:8790/health || exit 1
CMD ["python", "/app/reports.py"]
