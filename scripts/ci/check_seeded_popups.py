"""Check the seeded API against the disposable Compose database for CI."""

import json
import os
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import urlopen


API_URL = "http://127.0.0.1:18083/popups"


def mysql(sql):
    output = subprocess.check_output(
        [
            "docker", "compose", "exec", "-T", "mysql", "sh", "-c",
            'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -N -u "$MYSQL_USER" "$MYSQL_DATABASE" -e "$1"',
            "sh", sql,
        ],
        text=True,
    )
    return output.splitlines()


def verify_seed_replay():
    counts = mysql("""
        SELECT (SELECT COUNT(*) FROM users), (SELECT COUNT(*) FROM popups),
               (SELECT COUNT(*) FROM popup_slots), (SELECT COUNT(DISTINCT popup_id) FROM popup_slots),
               (SELECT COUNT(*) FROM flyway_dev_seed_history WHERE type = 'SQL' AND success);
    """)
    organizers, popups, slots, popups_with_slots, migrations = map(int, counts[0].split("\t"))
    assert (organizers, popups, popups_with_slots, migrations) == (25, 500, 500, 5), counts
    assert slots > popups, counts

    checksum_query = "CHECKSUM TABLE users, popups, popup_slots, reservations, flyway_dev_seed_history EXTENDED;"
    before = mysql(checksum_query)
    assert len(before) == 5 and all(not row.endswith("\tNULL") for row in before), before
    subprocess.run(["docker", "compose", "run", "--rm", "--no-deps", "flyway-dev"], check=True)
    after = mysql(checksum_query)
    assert before == after, f"Seed replay changed existing rows or migration history: {before} -> {after}"
    print(f"PASS Flyway replay: {popups} popups, {slots} slots, {migrations} applied batches; checksums unchanged.", flush=True)


def request_page(**params):
    url = f"{API_URL}?{urlencode(params)}" if params else API_URL
    with urlopen(url, timeout=5) as response:
        return json.load(response)


def wait_for_api(process):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f"Backend exited with status {process.returncode}")
        try:
            return request_page()
        except HTTPError:
            raise
        except URLError:
            time.sleep(0.5)
    raise RuntimeError("GET /popups did not become ready within 60 seconds")


def verify_pages(expected_ids, size):
    total_pages = (len(expected_ids) + size - 1) // size
    seen_statuses = set()
    for index in range(total_pages + 1):
        page = request_page(page=index, size=size)
        assert (page["page"], page["size"], page["totalPages"]) == (index, size, total_pages), page
        expected_page = expected_ids[index * size:(index + 1) * size]
        actual_page = [row["popupId"] for row in page["content"]]
        assert actual_page == expected_page, f"size={size}, page={index}: {actual_page} != {expected_page}"
        seen_statuses.update(row["status"] for row in page["content"])
    assert seen_statuses == {"OPEN", "SCHEDULED"}, seen_statuses
    print(f"PASS GET /popups size={size}: {len(expected_ids)} ordered rows, {total_pages} pages and an empty final response.", flush=True)


def verify_http(jar):
    # Test against a fixed list of expected IDs from MySQL, including the ID tiebreaker.
    expected_ids = [int(row) for row in mysql("""
        SELECT id FROM popups
        WHERE operation_end_date >= DATE(UTC_TIMESTAMP() + INTERVAL 9 HOUR)
        ORDER BY booking_opens_at, id;
    """)]
    assert 0 < len(expected_ids) < 500, expected_ids

    with tempfile.TemporaryFile(mode="w+", encoding="utf-8") as log:
        process = subprocess.Popen(
            ["java", "-jar", jar, "--server.address=127.0.0.1", "--server.port=18083"],
            stdout=log,
            stderr=subprocess.STDOUT,
        )
        try:
            default_page = wait_for_api(process)
            assert (default_page["page"], default_page["size"]) == (0, 20), default_page
            assert [row["popupId"] for row in default_page["content"]] == expected_ids[:20], default_page
            for size in (20, 25):
                verify_pages(expected_ids, size)
            try:
                request_page(size=101)
            except HTTPError as error:
                with error:
                    assert error.code == 400 and json.load(error)["code"] == "VALIDATION_FAILED"
            else:
                raise AssertionError("Expected 400 VALIDATION_FAILED for size=101")
            print("PASS GET /popups defaults and maximum page size.", flush=True)
        except BaseException:
            log.seek(0)
            print(log.read(), file=sys.stderr)
            raise
        finally:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


if __name__ == "__main__":
    if not os.environ.get("COMPOSE_PROJECT_NAME", "").startswith("popeye-ci-seed-"):
        raise SystemExit("Run against a disposable popeye-ci-seed-* Compose project.")
    verify_seed_replay()
    verify_http(sys.argv[1])
