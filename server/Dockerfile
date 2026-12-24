FROM python:3.13-alpine
COPY reports.py /app/reports.py
RUN adduser -D -u 1000 app && mkdir /data && chown app /data
USER app
ENV DATA=/data PORT=8790 PYTHONUNBUFFERED=1
HEALTHCHECK --interval=60s CMD ["python", "-c", "import os,socket;p=os.environ.get('SOCKET');s=socket.socket(socket.AF_UNIX) if p else socket.socket();s.settimeout(5);s.connect(p or ('127.0.0.1',8790));s.sendall(b'GET /health HTTP/1.0\\r\\n\\r\\n');assert b' 200 ' in s.recv(99)"]
CMD ["python", "/app/reports.py"]
