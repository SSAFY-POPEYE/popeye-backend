"""Exercise both built jars with separate Redis ACLs, no service URLs and disposable databases."""
import contextlib
import http.client
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time
import uuid


def run(*args, **kwargs):
    return subprocess.check_output(args, text=True, **kwargs).strip()


class StartupPending(Exception):
    """The application is reachable but its health checks are not yet ready."""


def wait(check, seconds=60):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            if check():
                return
        except (OSError, http.client.HTTPException, StartupPending):
            pass
        time.sleep(0.1)
    raise TimeoutError("Readiness condition not met")


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def request(port, path, expected, body=None, headers=None):
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=8)
    try:
        conn.request("GET" if body is None else "POST", path, None if body is None else json.dumps(body),
                     {"Content-Type": "application/json", **(headers or {})})
        response = conn.getresponse()
        result = json.loads(response.read() or b"{}")
        if path == "/actuator/health" and expected == 200 and response.status == 503:
            raise StartupPending()
        if response.status != expected:
            raise AssertionError((path, response.status, result.get("code")))
        return result
    finally:
        conn.close()


def check():
    with contextlib.ExitStack() as cleanup:
        tmp = Path(cleanup.enter_context(tempfile.TemporaryDirectory()))
        credentials = {user: secrets.token_hex(24) for user in ("core", "queue")}
        env = dict(os.environ, JWT_KEY_DIR=str(tmp), MYSQL_HOST="127.0.0.1", REDIS_HOST="127.0.0.1",
                   MYSQL_PASSWORD=secrets.token_hex(24), QUEUE_INTERNAL_SECRET=secrets.token_hex(24),
                   JWT_ACCESS_TOKEN_TTL="300s", AUTH_MAX_CONCURRENT_LOGINS="2", QUEUE_WORKER_ENABLED="true",
                   QUEUE_GLOBAL_CAPACITY="2", QUEUE_POPUP_CAPACITY="2", QUEUE_CALL_BATCH_SIZE="2",
                   QUEUE_WORKER_INTERVAL="250ms", CORE_REDIS_PASSWORD=credentials["core"],
                   QUEUE_REDIS_PASSWORD=credentials["queue"])
        services = json.loads(run("docker", "compose", "-f", "deploy/compose.app.yaml", "-f",
                                  "deploy/compose.independent.yaml", "config", "--format", "json", env=env))["services"]
        assert "QUEUE_BASE_URL" not in services["core-app"]["environment"]
        assert "QUEUE_CORE_BASE_URL" not in services["queue-app"]["environment"]

        def container(port, image, *args):
            name = "independent-" + uuid.uuid4().hex[:12]
            run("docker", "run", "-d", "--name", name, "-p", f"127.0.0.1::{port}", *args, image)
            cleanup.callback(run, "docker", "rm", "-fv", name)
            return name, run("docker", "port", name, str(port)).split(":")[-1]

        mysql, db_port = container(3306, "mysql:8.4", "-e", "MYSQL_DATABASE=popeye", "-e", "MYSQL_USER=popeye",
                                   "-e", "MYSQL_PASSWORD=" + env["MYSQL_PASSWORD"], "-e", "MYSQL_RANDOM_ROOT_PASSWORD=yes")
        redis, redis_port = container(6379, "redis:7.4")

        def report_denials():
            denied = json.loads(run("docker", "exec", redis, "redis-cli", "--json", "ACL", "LOG", "10"))
            for event in denied:
                if event["reason"] == "command":
                    print("ACL denied", event["username"], event["object"])

        cleanup.callback(report_denials)

        def sql(statement):
            return run("docker", "exec", "-i", "-e", "MYSQL_PWD=" + env["MYSQL_PASSWORD"], mysql,
                       "mysql", "-h127.0.0.1", "-upopeye", "-N", "popeye", input=statement, stderr=subprocess.DEVNULL)

        def ready():
            try:
                return sql("SELECT 1") == "1"
            except subprocess.CalledProcessError:
                return False

        wait(ready, 90)
        for line in Path("deploy/redis-independent.acl.template").read_text().splitlines():
            role, *rules = line.split()
            assert role == "user"
            user = rules.pop(0)
            result = run("docker", "exec", redis, "redis-cli", "ACL", "SETUSER", user,
                         *rules, ">" + credentials[user])
            assert result == "OK", "Redis ACL rejected"
        for user, cmd, key, value in (("queue", "SET", "{popeye-queue}:generation", "invalid"),
                                      ("core", "ZREM", "{popeye-queue}:test:waiting:1", "ticket")):
            denial = run("docker", "exec", redis, "redis-cli", "ACL", "DRYRUN", user, cmd, key, value)
            assert "no permissions" in denial, "The other service's keys must be protected"
        run("openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048",
            "-out", tmp / "private.pem", stderr=subprocess.DEVNULL)
        run("openssl", "pkey", "-in", tmp / "private.pem", "-pubout", "-out", tmp / "public.pem")

        processes = []

        def start(role, legacy_ports=None):
            app = role + "-app"
            jar, = [p for p in Path(app, "build/libs").glob("*.jar") if not p.name.endswith("-plain.jar")]
            port = legacy_ports[role] if legacy_ports else free_port()
            settings = dict(services[app]["environment"], REDIS_PORT=redis_port, SERVER_PORT=str(port),
                            QUEUE_SERVER_PORT=str(port), SERVER_ADDRESS="127.0.0.1",
                            JWT_PUBLIC_KEY_PATH=str(tmp / "public.pem"), PATH=os.environ["PATH"])
            if role == "core":
                settings.update(JWT_PRIVATE_KEY_PATH=str(tmp / "private.pem"),
                                DB_URL=f"jdbc:mysql://127.0.0.1:{db_port}/popeye?allowPublicKeyRetrieval=true")
            if legacy_ports:
                settings["POPEYE_QUEUE_INDEPENDENT"] = "false"
                settings["QUEUE_INTERNAL_SECRET"] = env["QUEUE_INTERNAL_SECRET"]
                if role == "core":
                    settings["QUEUE_BASE_URL"] = f"http://127.0.0.1:{legacy_ports['queue']}"
                else:
                    settings["QUEUE_CORE_BASE_URL"] = f"http://127.0.0.1:{legacy_ports['core']}"
                    settings["SPRING_DATA_REDIS_USERNAME"] = "legacy"
                    settings["SPRING_DATA_REDIS_PASSWORD"] = credentials["legacy"]
            log = cleanup.enter_context((tmp / (role + ".log")).open("w"))
            process = subprocess.Popen(["java", "-jar", jar], env=settings, stdout=log, stderr=subprocess.STDOUT)
            processes.append(process)
            cleanup.callback(process.wait, timeout=15)
            cleanup.callback(process.terminate)

            def healthy():
                if process.poll() is not None:
                    raise RuntimeError(app + " exited during startup")
                return request(port, "/actuator/health", 200)["status"] == "UP"

            wait(healthy)
            return port

        core, queue = start("core"), start("queue")
        account = {"email": "check@example.test", "password": "Deploy-check!1234"}
        request(core, "/api/auth/signup", 201, dict(account, name="Check", birthDate="2000-01-01",
                                                 gender="UNDISCLOSED", phone="01000000000"))
        jwt = request(core, "/api/auth/login", 200, account)["data"]["accessToken"]
        member = {"Authorization": "Bearer " + jwt}
        sql("""INSERT INTO popups(owner_id,name,location,description,operation_start_date,operation_ends_at,
             booking_opens_at,max_companions,visibility) VALUES
             (1,'test','Seoul','fixture',UTC_DATE(),UTC_TIMESTAMP()+INTERVAL 3 DAY,NOW()-INTERVAL 1 DAY,1,'ENABLED');
             INSERT INTO popup_slots (popup_id,starts_at,ends_at,capacity) VALUES
             (1,NOW()+INTERVAL 1 DAY,NOW()+INTERVAL 2 DAY,1);""")
        admin = {"X-Internal-Secret": env["QUEUE_INTERNAL_SECRET"]}
        command = "/internal/queue/resume"
        request(core, command, 403, {}, member)
        request(core, command, 200, {}, admin)
        path = "/api/popups/1"
        ticket = request(queue, path + "/queue/tickets", 201, {}, member)["data"]["ticket"]["ticketId"]
        wait(lambda: request(queue, path + "/me", 200, headers=member)["code"] == "QUEUE_READY", 8)
        entry = request(queue, path + "/entry", 200, {"ticketId": ticket}, member)["data"]
        auth = dict(member, **{"X-Entry-Token": entry["entryToken"], "Idempotency-Key": str(uuid.uuid4())})
        request(queue, path + "/entry/start", 200, {}, auth)
        request(core, path + "/reservations", 404, {"slotId": "999"}, auth)
        auth["Idempotency-Key"] = str(uuid.uuid4())
        request(core, path + "/reservations", 201, {"slotId": "1"}, auth)
        wait(lambda: sql("SELECT COUNT(*) FROM queue_outbox WHERE delivered_at IS NULL") == "0", 8)
        request(core, command, 200, {}, admin)
        assert request(queue, path + "/queue/tickets", 409, {}, member)["code"] == "ALREADY_RESERVED"
        assert sql("SELECT booked_count FROM popup_slots WHERE id=1") == "1"
        assert request(core, "/internal/queue/context?popupId=1&memberId=1", 200,
                       headers=admin)["reservation"]["reservationId"] == request(
            queue, path + "/me", 200, headers=member)["data"]["reservationId"]
        generation = request(core, "/internal/queue/control", 200, headers=admin)["generation"]
        request(core, "/internal/queue/pause", 200, {"generation": generation}, admin)
        request(queue, path + "/queue/tickets", 503, {}, member)
        assert sql("SELECT COUNT(*) FROM queue_reservation_claims WHERE status='PENDING'") == "0"
        print("PASS: no internal URL, login, issue, admission, failed and successful booking, Outbox and recovery")

        for process in reversed(processes):
            process.terminate()
            process.wait(timeout=15)
        # Legacy queue owns its marker and therefore requires its own SET permission.
        credentials["legacy"] = secrets.token_hex(24)
        result = run("docker", "exec", redis, "redis-cli", "ACL", "SETUSER", "legacy", "reset", "on",
                     "~{popeye-queue}:*", "+ping", "+client|setinfo", "+get", "+set", "+eval", "+evalsha",
                     "+smembers", "+zrangebyscore", "+zrange", ">" + credentials["legacy"])
        assert result == "OK"
        ports = {"core": core, "queue": queue}
        start("core", ports)
        start("queue", ports)
        request(queue, command, 200, {}, admin)
        assert request(queue, path + "/queue/tickets", 409, {}, member)["code"] == "ALREADY_RESERVED"
        assert request(queue, path + "/me", 200, headers=member)["code"] == "RESERVATION_CONFIRMED"
        assert sql("SELECT COUNT(*) FROM reservations") == "1"
        print("PASS: manual HTTP rollback retained the confirmed reservation")


if __name__ == "__main__":
    check()
