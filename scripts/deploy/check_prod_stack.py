#!/usr/bin/env python3
"""Start the production container stack with disposable inputs and check its public boundary.

Run from the repository root: python3 scripts/deploy/check_prod_stack.py [--keep]
The script generates throwaway keys and secrets. They are not production values.
"""
import argparse
import datetime
import json
import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid

COMPOSE_FILE = os.path.join("deploy", "compose.prod.yaml")
PROJECT = "popeye-deploy-check"
HTTP_PORT = int(os.environ.get("DEPLOY_CHECK_HTTP_PORT", "18080"))
ROOT = f"http://127.0.0.1:{HTTP_PORT}"
# Only the reverse proxy may publish a host port.
PUBLIC_SERVICES = {"nginx"}
APP_SERVICES = {"core-app", "queue-app", "mysql", "redis", "nginx", "prometheus"}
REPORT_QUERY_FILE = os.path.join("docs", "admin-report-prometheus.promql")
SCRAPE_TARGETS = {"core-app:8080", "queue-app:8081"}


def compose(env_file, *args, capture=False, check=True):
    command = ["docker", "compose", "-p", PROJECT, "-f", COMPOSE_FILE, "--env-file", env_file, *args]
    return subprocess.run(command, check=check, text=True, encoding="utf-8", errors="replace",
                          capture_output=capture)


def write_inputs(workdir):
    key_dir = os.path.join(workdir, "jwt")
    os.makedirs(key_dir)
    private_key = os.path.join(key_dir, "private.pem")
    subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048",
                    "-out", private_key], check=True, capture_output=True)
    subprocess.run(["openssl", "pkey", "-in", private_key, "-pubout", "-out",
                    os.path.join(key_dir, "public.pem")], check=True, capture_output=True)
    values = {
        "HTTP_PORT": str(HTTP_PORT),
        "JWT_KEY_DIR": key_dir.replace("\\", "/"),
        "MYSQL_PASSWORD": secrets.token_urlsafe(18),
        "MYSQL_ROOT_PASSWORD": secrets.token_urlsafe(18),
        "QUEUE_INTERNAL_SECRET": secrets.token_urlsafe(32),
        "JWT_ACCESS_TOKEN_TTL": "1h",
        "AUTH_MAX_CONCURRENT_LOGINS": "4",
        "QUEUE_GLOBAL_CAPACITY": "200",
        "QUEUE_POPUP_CAPACITY": "200",
        "QUEUE_CALL_BATCH_SIZE": "50",
        "QUEUE_WORKER_ENABLED": "false",
        "QUEUE_WORKER_INTERVAL": "1s",
        # Same single-line form the deployment guide puts into deploy/.env.
        "REPORT_PROMETHEUS_QUERY": " ".join(open(REPORT_QUERY_FILE, encoding="utf-8").read().split()),
    }
    env_file = os.path.join(workdir, "deploy-check.env")
    with open(env_file, "w", encoding="utf-8", newline="\n") as handle:
        for name, value in values.items():
            handle.write(f"{name}={value}\n")
    return env_file


def request(method, path, *, json_data=None, token=None, extra_headers=None):
    body = None if json_data is None else json.dumps(json_data).encode()
    headers = {"Accept": "application/json", **(extra_headers or {})}
    if body is not None:
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(ROOT + path, method=method, data=body, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=10) as response:
            return response.status, dict(response.headers), response.read().decode()
    except urllib.error.HTTPError as failure:
        return failure.code, dict(failure.headers), failure.read().decode()


def code_of(text):
    try:
        return json.loads(text).get("code")
    except (ValueError, AttributeError):
        return None


def wait_until_ready(deadline_seconds=240):
    deadline = time.monotonic() + deadline_seconds
    while time.monotonic() < deadline:
        try:
            status, _, _ = request("GET", "/api/server-time")
            if status == 200:
                status, _, _ = request("GET", "/api/popups/1/queue/status")
                if status != 502:
                    return
        except (urllib.error.URLError, ConnectionError, TimeoutError):
            pass
        time.sleep(2)
    raise AssertionError("stack did not answer through the proxy in time")


def expect(condition, message):
    if not condition:
        raise AssertionError(message)
    print(f"ok - {message}", flush=True)


def check_published_ports(env_file):
    listing = compose(env_file, "ps", "--format", "json", capture=True).stdout
    rows = [json.loads(line) for line in listing.splitlines() if line.strip()]
    if len(rows) == 1 and isinstance(rows[0], list):
        rows = rows[0]
    running = {row["Service"] for row in rows}
    expect(APP_SERVICES <= running, f"all services are running ({', '.join(sorted(APP_SERVICES))})")
    for row in rows:
        published = [p for p in row.get("Publishers") or [] if p.get("PublishedPort")]
        if row["Service"] in PUBLIC_SERVICES:
            # IPv4 and IPv6 bindings of one port appear as separate entries.
            expect({p["PublishedPort"] for p in published} == {HTTP_PORT},
                   f"{row['Service']} publishes only port {HTTP_PORT}")
        else:
            expect(not published, f"{row['Service']} publishes no host port")


def check_routes():
    status, _, _ = request("GET", "/api/server-time")
    expect(status == 200, "GET /api/server-time reaches core-app")
    status, _, text = request("GET", "/api/popups")
    expect(status == 200 and code_of(text) is not None, "GET /api/popups reaches core-app with migrated schema")

    email = f"deploy-check-{uuid.uuid4().hex[:12]}@example.test"
    account = {"email": email, "password": "Deploy-check!1234"}
    status, _, text = request("POST", "/api/auth/signup", json_data={
        **account, "name": "Deploy Check", "birthDate": "2000-01-01",
        "gender": "UNDISCLOSED", "phone": "01000000000"})
    expect(status == 201, f"signup succeeds through the proxy (got {status} {code_of(text)})")
    status, _, text = request("POST", "/api/auth/login", json_data=account)
    expect(status == 200, f"login succeeds through the proxy (got {status} {code_of(text)})")
    token = json.loads(text)["data"]["accessToken"]

    # Only queue-app answers these paths with 404 POPUP_NOT_FOUND (it asks core-app for the popup
    # context). Routed to core-app they would be rejected as unknown paths (401/403) instead.
    queue_paths = [("GET", "/api/popups/999999/queue/status", None, None),
                   ("GET", "/api/popups/999999/me", token, None),
                   ("POST", "/api/popups/999999/queue/tickets", token, {}),
                   ("POST", "/api/popups/999999/entry", token, {"ticketId": str(uuid.uuid4())})]
    for method, path, auth, body in queue_paths:
        status, _, text = request(method, path, json_data=body, token=auth)
        expect(status == 404 and code_of(text) == "POPUP_NOT_FOUND",
               f"{method} {path} is served by queue-app (got {status} {code_of(text)})")

    # core-app owns the rest of /api/popups/{popupId}/**.
    # core-app checks the entry permission first; queue-app has no such route.
    status, _, text = request("GET", "/api/popups/999999/time-slots", token=token)
    expect(status == 403 and code_of(text) == "NOT_ENTERED",
           f"GET /time-slots is served by core-app (got {status} {code_of(text)})")
    status, _, text = request("GET", "/api/popups/999999")
    expect(status == 404 and code_of(text) == "POPUP_NOT_FOUND",
           f"GET /api/popups/{{popupId}} is served by core-app (got {status} {code_of(text)})")

    for path in ("/internal/queue/control", "/internal/queue/context?popupId=1",
                 "/actuator/health", "/swagger-ui/index.html", "/swagger-ui.html", "/v3/api-docs/auth"):
        status, _, text = request("GET", path)
        expect(status == 404 and code_of(text) is None, f"{path} is blocked at the proxy")
    status, _, _ = request("POST", "/internal/queue/resume", json_data={})
    expect(status == 404, "POST /internal/queue/resume is blocked at the proxy")


def check_prometheus_targets(env_file, deadline_seconds=90):
    deadline = time.monotonic() + deadline_seconds
    healthy = set()
    while time.monotonic() < deadline:
        listing = compose(env_file, "exec", "-T", "prometheus", "wget", "-qO-",
                          "http://127.0.0.1:9090/api/v1/targets", capture=True, check=False).stdout
        try:
            targets = json.loads(listing)["data"]["activeTargets"]
            healthy = {t["labels"]["instance"] for t in targets if t["health"] == "up"}
        except (ValueError, KeyError):
            healthy = set()
        if SCRAPE_TARGETS <= healthy:
            break
        time.sleep(3)
    expect(SCRAPE_TARGETS <= healthy, f"prometheus scrapes {', '.join(sorted(SCRAPE_TARGETS))} (up: {sorted(healthy)})")


def check_admin_report(env_file):
    email = f"deploy-admin-{uuid.uuid4().hex[:12]}@example.test"
    account = {"email": email, "password": "Deploy-check!1234"}
    status, _, _ = request("POST", "/api/auth/signup", json_data={
        **account, "name": "Deploy Admin", "birthDate": "2000-01-01",
        "gender": "UNDISCLOSED", "phone": "01000000000"})
    expect(status == 201, "admin fixture signs up")
    # Same manual promotion the deployment guide uses for the first ADMIN account.
    compose(env_file, "exec", "-T", "mysql", "sh", "-c",
            'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" "$MYSQL_DATABASE" '
            f"-e \"UPDATE users SET role='ADMIN' WHERE email='{email}'\"")
    status, _, text = request("POST", "/api/auth/login", json_data=account)
    token = json.loads(text)["data"]["accessToken"]

    started = datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0)
    for _ in range(20):
        request("POST", "/api/popups/999999/queue/tickets", json_data={}, token=token)
        time.sleep(0.25)
    time.sleep(20)  # two scrapes at the 5s interval plus range-query alignment
    ended = datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0) - datetime.timedelta(seconds=2)
    status, _, text = request("POST", "/api/admin/reports", token=token,
                              extra_headers={"Idempotency-Key": str(uuid.uuid4())},
                              json_data={"from": started.isoformat(), "to": ended.isoformat(),
                                         "memo": "deploy check"})
    expect(status == 201, f"POST /api/admin/reports builds a report from Prometheus (got {status} {code_of(text)})")
    report_id = json.loads(text)["data"]["reportId"]
    status, _, text = request("GET", f"/api/admin/reports/{report_id}", token=token)
    rows = json.loads(text)["data"]["metrics"]["rows"]
    tickets = sum(row["values"]["ticketRequests"] or 0 for row in rows)
    expect(tickets > 0, f"report counts ticket requests scraped from queue-app (got {tickets})")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--keep", action="store_true", help="leave the stack running after the check")
    args = parser.parse_args()
    if not os.path.isfile(COMPOSE_FILE):
        print(f"FAIL: {COMPOSE_FILE} is missing", file=sys.stderr)
        return 1
    workdir = tempfile.mkdtemp(prefix="popeye-deploy-check-")
    env_file = write_inputs(workdir)
    try:
        compose(env_file, "up", "-d", "--build", "--wait", "--wait-timeout", "240")
        wait_until_ready()
        check_published_ports(env_file)
        check_routes()
        check_prometheus_targets(env_file)
        check_admin_report(env_file)
        print("PASS: production stack boundary", flush=True)
        return 0
    except (AssertionError, subprocess.CalledProcessError) as failure:
        print(f"FAIL: {failure}", file=sys.stderr)
        compose(env_file, "logs", "--tail", "80", check=False)
        return 1
    finally:
        if not args.keep:
            compose(env_file, "down", "--volumes", check=False)
            shutil.rmtree(workdir, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
