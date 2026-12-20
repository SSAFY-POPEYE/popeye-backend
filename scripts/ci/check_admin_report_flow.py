"""Exercise API-19 through API-22 against a running core app and controlled HTTP upstreams."""

import json
import os
import re
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


BUILD = Path("core-app/build")
APP_LOG = BUILD / "report-http/core-app.log"
TOMCAT_PORT = re.compile(r"Tomcat started on port (\d+)")
SEOUL = timezone(timedelta(hours=9))
METRIC_KEYS = {
    "ticketRequests", "ticketSucceeded", "ticketRejected", "ticketP50Ms", "ticketP99Ms", "queueWaiting",
    "currentEntryNumber", "reservationRequests", "reservationSucceeded", "reservationSoldOut",
    "reservationP50Ms", "reservationP99Ms", "serverErrors", "dbConnectionWaits", "redisResponseMs",
}


class Scenario:
    def __init__(self):
        self.lock = threading.Lock()
        self.prometheus_calls = []
        self.ai_inputs = []
        self.ai_started = [threading.Event() for _ in range(4)]
        self.release_ai = [threading.Event() for _ in range(2)]
        self.upstream_error = []

    def snapshot(self):
        with self.lock:
            return len(self.prometheus_calls), len(self.ai_inputs)


scenario = Scenario()


class Upstreams(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, status, payload):
        data = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        try:
            body = self.rfile.read(int(self.headers["Content-Length"]))
            if self.path == "/api/v1/query_range":
                self.metrics(body)
            elif self.path == "/v1/chat/completions":
                self.analysis(body)
            else:
                self.reply(404, {})
        except Exception as error:
            with scenario.lock:
                scenario.upstream_error.append(repr(error))
            self.reply(500, {"error": type(error).__name__})

    def metrics(self, body):
        form = urllib.parse.parse_qs(body.decode(), strict_parsing=True)
        start, end, step = (Decimal(form[field][0]) for field in ("start", "end", "step"))
        assert end - start == step == 60, form
        assert form["query"] == ['report_values{window="60000ms"}'], form
        with scenario.lock:
            scenario.prometheus_calls.append(form)
        series = [
            {"metric": {"report_metric": "ticketRequests"}, "values": [[float(start), "12"], [float(end), "26"]]},
            {"metric": {"report_metric": "reservationSoldOut"}, "values": [[float(start), "0"]]},
        ]
        self.reply(200, {"status": "success", "data": {"resultType": "matrix", "result": series}})

    def analysis(self, raw):
        request = json.loads(raw)
        prompt = json.loads(request["messages"][1]["content"])
        with scenario.lock:
            index = len(scenario.ai_inputs)
            scenario.ai_inputs.append(prompt)
        assert index < 4, f"Unexpected extra AI request #{index + 1}"
        assert set(prompt) == {"memo", "metrics"}, prompt.keys()
        scenario.ai_started[index].set()
        if index < 2:
            assert scenario.release_ai[index].wait(20), f"AI fixture #{index + 1} wasn't released"
        if index == 2:
            self.reply(502, {"error": "fixture AI outage"})
            return
        from_label = datetime.fromisoformat(prompt["metrics"]["rows"][0]["from"]).strftime("%H:%M:%S")
        to_label = datetime.fromisoformat(prompt["metrics"]["rows"][0]["to"]).strftime("%H:%M:%S")
        evidence_value = 999 if index == 0 else 12
        result = {
            "summary": "초기 분석" if index == 0 else "다시 분석한 결과",
            "phases": [{"from": from_label, "to": to_label, "situation": "번호표 발급 요청 확인"}],
            "bottleneck": {"where": "번호표 API", "evidence": [f"{from_label} 번호표 요청 {evidence_value}건"]},
            "nextActions": ["동일 조건으로 다시 측정"],
        }
        self.reply(200, {"choices": [{"message": {"content": json.dumps(result, ensure_ascii=False)}}]})


def service_port(service, port):
    binding = subprocess.check_output(
        ["docker", "compose", "port", service, str(port)], text=True, timeout=10,
    ).strip()
    host, separator, exposed_port = binding.rpartition(":")
    if not separator or host != "127.0.0.1" or not exposed_port.isdecimal():
        raise AssertionError(f"Expected loopback port for the isolated {service} service, got {binding!r}")
    return exposed_port


class App:
    def __init__(self, port):
        self.root = f"http://127.0.0.1:{port}"

    def request(self, method, path, expected, *, json_data=None, token=None, key=None, code=None):
        headers = {"Accept": "application/json"}
        body = None
        if json_data is not None:
            body = json.dumps(json_data).encode()
            headers["Content-Type"] = "application/json"
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if key:
            headers["Idempotency-Key"] = key
        request = urllib.request.Request(self.root + path, method=method, data=body, headers=headers)
        try:
            response = urllib.request.urlopen(request, timeout=8)
        except urllib.error.HTTPError as failure:
            response = failure
        with response:
            raw = response.read()
            if response.status != expected:
                try:
                    error = json.loads(raw).get("code", "no API code")
                except (ValueError, AttributeError):
                    error = "unrecognized response"
                raise AssertionError(f"{method} {path}: expected {expected}, received {response.status} ({error})")
            payload = json.loads(raw)
            if code:
                assert payload.get("code") == code, f"{method} {path}: expected code {code}, got {payload.get('code')}"
            return payload

    def get_report(self, token, report_id):
        return self.request("GET", f"/api/admin/reports/{report_id}", 200, token=token, code="ADMIN_REPORT_DETAIL")["data"]

    def list_reports(self, token):
        return self.request("GET", "/api/admin/reports", 200, token=token, code="ADMIN_REPORT_LIST")["data"]

    def start_analysis(self, token, report_id):
        data = self.request("POST", f"/api/admin/reports/{report_id}/ai-analysis", 202, token=token,
                            code="ADMIN_REPORT_AI_STARTED")["data"]
        assert data == {"reportId": report_id, "aiStatus": "ANALYZING"}, data

    def wait_status(self, token, report_id, expected):
        deadline = time.monotonic() + 12
        while time.monotonic() < deadline:
            data = self.get_report(token, report_id)
            if data["aiStatus"] == expected:
                return data
            time.sleep(0.1)
        raise AssertionError(f"Report did not reach {expected}: {data['aiStatus']}")


def wait_for_start(process):
    deadline = time.monotonic() + 45
    app = None
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise AssertionError(f"Core app exited with {process.returncode}; see {APP_LOG}")
        if app is None:
            port = TOMCAT_PORT.search(APP_LOG.read_text())
            if port:
                app = App(int(port.group(1)))
        if app:
            try:
                result = app.request("GET", "/actuator/health", 200)
                if result["status"] == "UP":
                    return app
            except (urllib.error.URLError, AssertionError):
                pass
        time.sleep(0.2)
    raise AssertionError(f"Core app did not become healthy; see {APP_LOG}")


def signup(app, email):
    password = "Test-only!1234"
    app.request("POST", "/api/auth/signup", 201, json_data={
        "email": email, "password": password, "name": "Report Fixture",
        "birthDate": "2000-01-01", "gender": "UNDISCLOSED", "phone": "01000000000",
    })
    return {"email": email, "password": password}


def log_in(app, account, role):
    data = app.request("POST", "/api/auth/login", 200, json_data=account)["data"]
    assert data["member"]["role"] == role
    return data["accessToken"]


def promote(email):
    sql = f"UPDATE users SET role='ADMIN' WHERE email='{email}';"
    command = ["docker", "compose", "exec", "-T", "mysql", "sh", "-c",
               'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"']
    subprocess.run(command, input=sql, text=True, check=True, timeout=10)


def run_flow(app):
    uid = uuid.uuid4().hex[:10]
    admin_account = signup(app, f"report-admin-{uid}@example.test")
    member_account = signup(app, f"report-member-{uid}@example.test")
    promote(admin_account["email"])
    admin = log_in(app, admin_account, "ADMIN")
    member = log_in(app, member_account, "USER")
    assert app.list_reports(admin)["items"] == []
    print("PASS: empty list and role setup", flush=True)

    begin = datetime.now(SEOUL).replace(second=0, microsecond=0) - timedelta(minutes=10)
    interval = {"from": begin.isoformat(), "to": (begin + timedelta(minutes=2)).isoformat()}
    report = {**interval, "memo": "HTTP integration report"}
    key = str(uuid.uuid4())
    created = app.request("POST", "/api/admin/reports", 201, json_data=report, token=admin, key=key,
                          code="ADMIN_REPORT_CREATED")["data"]
    report_id = created["reportId"]
    assert isinstance(report_id, str) and report_id.isdecimal() and created["aiStatus"] == "ANALYZING", created
    assert scenario.ai_started[0].wait(8), "Initial analysis did not enter upstream"

    items = app.list_reports(admin)
    assert len(items["items"]) == items["totalElements"] == 1
    listed = items["items"][0]
    assert listed["reportId"] == report_id and listed["aiStatus"] == "ANALYZING" and listed["memo"] == report["memo"]
    initial = app.get_report(admin, report_id)
    assert initial["aiStatus"] == "ANALYZING" and initial["ai"] is None and initial["evidenceMismatch"] is False
    assert {field: initial[field] for field in interval} == interval
    metrics = initial["metrics"]
    rows = metrics["rows"]
    assert len(rows) == 2 and all(set(row["values"]) == METRIC_KEYS for row in rows)
    assert [row["values"]["ticketRequests"] for row in rows] == [12, 26]
    assert rows[0]["values"]["reservationSoldOut"] == 0
    assert rows[1]["values"]["reservationSoldOut"] is None and rows[0]["values"]["queueWaiting"] is None
    assert scenario.ai_inputs[0] == {"memo": report["memo"], "metrics": metrics}
    print("PASS: API-20 creation visible in API-19 and API-21 during analysis", flush=True)

    replay = app.request("POST", "/api/admin/reports", 200, json_data=report, token=admin, key=key,
                         code="ADMIN_REPORT_CREATED")["data"]
    assert replay["reportId"] == report_id and replay["aiStatus"] == "ANALYZING"
    app.request("POST", "/api/admin/reports", 409, json_data={**report, "memo": "changed"}, token=admin, key=key,
                code="IDEMPOTENCY_KEY_REUSED")
    assert scenario.snapshot() == (1, 1)
    print("PASS: create replay kept the same report, one aggregation and one AI call", flush=True)

    for method, path in [
        ("POST", "/api/admin/reports"),
        ("GET", "/api/admin/reports"),
        ("GET", f"/api/admin/reports/{report_id}"),
        ("POST", f"/api/admin/reports/{report_id}/ai-analysis"),
    ]:
        payload = {"json_data": report, "key": str(uuid.uuid4())} if method == "POST" and path.endswith("/reports") else {}
        app.request(method, path, 401, code="UNAUTHORIZED", **payload)
        app.request(method, path, 403, token=member, code="FORBIDDEN", **payload)
    app.request("GET", "/api/admin/reports/9223372036854775807", 404, token=admin, code="REPORT_NOT_FOUND")
    app.request("POST", "/api/admin/reports/9223372036854775807/ai-analysis", 404, token=admin, code="REPORT_NOT_FOUND")
    assert scenario.snapshot() == (1, 1)
    print("PASS: all four endpoints require admin; missing detail and retry return 404", flush=True)

    scenario.release_ai[0].set()
    completed = app.wait_status(admin, report_id, "COMPLETED")
    assert completed["ai"]["summary"] == "초기 분석" and completed["evidenceMismatch"] is True
    assert completed["metrics"] == metrics

    barrier = threading.Barrier(2)

    def retry():
        barrier.wait(5)
        app.start_analysis(admin, report_id)

    with ThreadPoolExecutor(max_workers=2) as workers:
        pending = [workers.submit(retry) for _ in range(2)]
        for result in pending:
            result.result(timeout=12)
    assert scenario.ai_started[1].wait(8), "Reanalysis did not enter upstream"
    app.start_analysis(admin, report_id)
    assert app.list_reports(admin)["items"][0]["aiStatus"] == "ANALYZING"
    during_retry = app.get_report(admin, report_id)
    assert during_retry["ai"] is None and during_retry["aiStatus"] == "ANALYZING"
    assert during_retry["metrics"] == metrics
    assert scenario.ai_inputs[1] == scenario.ai_inputs[0] and scenario.snapshot() == (1, 2)

    scenario.release_ai[1].set()
    replaced = app.wait_status(admin, report_id, "COMPLETED")
    assert replaced["ai"]["summary"] == "다시 분석한 결과" and replaced["evidenceMismatch"] is False
    assert replaced["metrics"] == metrics
    assert replaced["createdAt"] == initial["createdAt"]
    assert app.get_report(admin, report_id) == replaced
    assert app.list_reports(admin)["items"][0]["aiStatus"] == "COMPLETED"
    assert scenario.snapshot() == (1, 2)
    print("PASS: concurrent API-22 reanalysis reused metrics, ran once and replaced the mismatched result", flush=True)

    failed_payload = {**interval, "memo": "HTTP integration AI outage"}
    other = app.request("POST", "/api/admin/reports", 201, json_data=failed_payload, token=admin,
                        key=str(uuid.uuid4()), code="ADMIN_REPORT_CREATED")["data"]["reportId"]
    assert other != report_id
    broken = app.wait_status(admin, other, "FAILED")
    assert broken["ai"] is None and broken["metrics"] == metrics and scenario.snapshot() == (2, 3)
    app.start_analysis(admin, other)
    recovered = app.wait_status(admin, other, "COMPLETED")
    assert recovered["metrics"] == metrics and recovered["evidenceMismatch"] is False and recovered["ai"]
    assert scenario.ai_inputs[2] == scenario.ai_inputs[3]
    assert scenario.snapshot() == (2, 4)
    assert [item["reportId"] for item in app.list_reports(admin)["items"]] == [other, report_id]
    assert not scenario.upstream_error, scenario.upstream_error
    print("PASS: AI outage preserved metrics and API-22 recovered FAILED to COMPLETED", flush=True)
    print("PASS: 2 reports, 2 monitoring requests, 4 AI requests in 2 complete workflows", flush=True)


def main():
    if not __debug__:
        raise SystemExit("Run without Python optimization so assertions are active.")
    if not os.environ.get("COMPOSE_PROJECT_NAME"):
        raise SystemExit("Set COMPOSE_PROJECT_NAME to the name of a fresh, isolated MySQL/Redis test project.")
    jars = list((BUILD / "libs").glob("*.jar"))
    boot_jars = [jar for jar in jars if not jar.name.endswith("-plain.jar")]
    if len(boot_jars) != 1:
        raise SystemExit("Expected one core-app boot JAR. Run ./gradlew :core-app:bootJar first.")
    jar = boot_jars[0]
    mysql_port = service_port("mysql", 3306)
    redis_port = service_port("redis", 6379)
    APP_LOG.parent.mkdir(parents=True, exist_ok=True)
    upstream = ThreadingHTTPServer(("127.0.0.1", 0), Upstreams)
    thread = threading.Thread(target=upstream.serve_forever, daemon=True)
    thread.start()
    upstream_url = f"http://127.0.0.1:{upstream.server_port}"
    environment = {
        **os.environ,
        "REPORT_PROMETHEUS_URL": upstream_url + "/api/v1/query_range",
        "REPORT_PROMETHEUS_QUERY": 'report_values{window="%WINDOW%"}',
        "REPORT_AI_URL": upstream_url + "/v1/chat/completions",
        "REPORT_AI_MODEL": "report-flow-fixture",
        "DB_URL": f"jdbc:mysql://127.0.0.1:{mysql_port}/popeye",
        "DB_USERNAME": "popeye",
        "DB_PASSWORD": "popeye-local",
        "REDIS_HOST": "127.0.0.1",
        "REDIS_PORT": redis_port,
    }
    with APP_LOG.open("w") as log:
        process = subprocess.Popen(
            ["java", "-jar", str(jar), "--server.address=127.0.0.1", "--server.port=0"],
            stdout=log, stderr=subprocess.STDOUT, env=environment)
        try:
            run_flow(wait_for_start(process))
        finally:
            for release in scenario.release_ai:
                release.set()
            process.terminate()
            try:
                process.wait(10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
            upstream.shutdown()
            upstream.server_close()


if __name__ == "__main__":
    main()
