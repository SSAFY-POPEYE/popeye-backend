"""Install validated RFC1918 queue origins and optionally reload a running cache."""
import argparse
import fcntl
import ipaddress
import os
from pathlib import Path
import subprocess
import tempfile

NETWORKS = tuple(map(ipaddress.ip_network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))


def install(directory, addresses, container):
    origins = sorted(set(map(ipaddress.IPv4Address, addresses)))
    if not origins or any(not any(ip in block for block in NETWORKS) for ip in origins):
        raise ValueError("Specify private IPv4 queue hosts only")
    content = "".join(f"server {ip}:8081 max_fails=1 fail_timeout=3s;\n" for ip in origins)
    directory.mkdir(exist_ok=True, parents=True)
    path = directory / "upstreams.conf"

    def replace(value):
        with tempfile.NamedTemporaryFile(mode="w", dir=directory, delete=False) as pending:
            pending.write(value)
            os.fchmod(pending.fileno(), 0o644)
        os.replace(pending.name, path)

    with (directory / ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        previous = path.read_text() if path.exists() else None
        replace(content)
        if container:
            try:
                for options in (["-t"], ["-s", "reload"]):
                    subprocess.run(["docker", "exec", container, "nginx", *options], check=True)
            except (OSError, subprocess.CalledProcessError):
                if previous is None:
                    path.unlink()
                else:
                    replace(previous)
                raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("addresses", nargs="+")
    parser.add_argument("--container")
    args = parser.parse_args()
    install(args.directory, args.addresses, args.container)
