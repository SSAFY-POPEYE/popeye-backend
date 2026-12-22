"""Disposable Docker network, real nginx master and two private HTTP origins."""
import http.client
import subprocess
import sys
import tempfile
import time
import uuid
from pathlib import Path


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).strip()


def test():
    root = Path(__file__).resolve().parents[2]
    template = root / "deploy/nginx/status.conf.template"
    assert "INTERNAL_ALB_DNS" not in template.read_text(), "status cache still requires the internal ALB"
    name = "status-test-" + uuid.uuid4().hex[:10]
    cache = name + "-cache"
    image = "nginx:1.28-alpine"
    containers = []
    docker("network", "create", name)
    try:
        with tempfile.TemporaryDirectory() as directory:
            def origin(label):
                target = name + "-" + label
                conf = Path(directory, label + ".conf")
                conf.write_text('server { listen 8081; location ~ /popups/99/ { return 503; } '
                                'location / { return 200 "' + label + '"; } }')
                docker("run", "-d", "--name", target, "--network", name, "-v",
                       f"{conf}:/etc/nginx/conf.d/default.conf:ro", image)
                containers.append(target)
                return docker("inspect", "-f", "{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}", target)

            def render(*ips, reload=False):
                subprocess.run([sys.executable, str(root / "scripts/deploy/status_upstreams.py"),
                                directory, *ips, *(["--container", cache] if reload else [])], check=True)

            first, second = origin("one"), origin("two")
            render(first, second)
            docker("run", "-d", "--network", name, "--name", cache, "-p", "127.0.0.1::80",
                   "-v", f"{directory}:/etc/popeye:ro", "-v", f"{template}:/etc/nginx/templates/default.conf.template:ro",
                   "-e", "CACHE_EPOCH=test", "-e", "NGINX_ENVSUBST_FILTER=^CACHE_EPOCH$", image)
            containers.append(cache)
            port = int(docker("port", cache, "80").split(":")[-1])

            def request(path, headers=None, method="GET"):
                client = http.client.HTTPConnection("127.0.0.1", port, timeout=4)
                try:
                    client.request(method, path, headers=headers or {})
                    response = client.getresponse()
                    return response.status, response.getheader("X-Cache"), response.read()
                finally:
                    client.close()

            def until(check):
                end = time.monotonic() + 10
                while time.monotonic() < end:
                    try:
                        if check():
                            return
                    except OSError:
                        pass
                    time.sleep(0.05)
                raise AssertionError("nginx did not reach expected state")

            until(lambda: request("/healthz")[0] == 200)
            path = "/api/popups/1/queue/status"
            assert request(path)[:2] == (200, "MISS")
            assert request(path)[:2] == (200, "HIT")
            assert request(path, {"Authorization": "Bearer test"})[1] == "BYPASS"
            assert request(path, method="POST")[0] == 405
            assert request("/internal/queue/control")[0] == 404
            assert request("/api/popups/1/me")[0] == 404
            for _ in range(2):
                assert request(path.replace("/1/", "/99/"))[:2] == (503, "MISS")
            docker("stop", "-t", "1", name + "-one")
            for i in range(2, 6):
                assert request(path.replace("/1/", f"/{i}/"))[2] == b"two"
            third = origin("three")
            render(third, reload=True)
            until(lambda: request(path + "?fresh=1")[2] == b"three")
            docker("stop", "-t", "1", name + "-three")
            assert request(path.replace("/1/", "/8/"))[0] in (502, 504)
            print("PASS: miss/hit, bypass, isolation, failover, reload and outage")
    finally:
        if containers:
            docker("rm", "-f", *containers)
        docker("network", "rm", name)


if __name__ == "__main__":
    test()
