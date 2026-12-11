"""Verify that replaying Flyway preserves the seeded Compose database."""

from datetime import datetime, time, timedelta
import os
import subprocess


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


def verify_seed_closing_times():
    rows = mysql("""
        SET SESSION time_zone = '+09:00';
        SELECT p.id, SUBSTRING_INDEX(SUBSTRING_INDEX(u.email, '@', 1), '-', -1),
               p.operation_ends_at + INTERVAL 9 HOUR, MAX(s.ends_at)
        FROM popups p
        JOIN users u ON u.id = p.owner_id
        JOIN popup_slots s ON s.popup_id = p.id
        GROUP BY p.id, u.email, p.operation_ends_at;
    """)
    assert len(rows) == 500, len(rows)
    for row in rows:
        popup_id, concept, end_time, last_slot_end = row.split("\t")
        actual_end = datetime.fromisoformat(end_time)
        day = (actual_end - timedelta(microseconds=1)).date()
        if day.weekday() in (4, 5) and concept in ("04", "06", "14"):
            planned_end = datetime.combine(day + timedelta(days=1), time())
        else:
            closing_hour = (19, 19, 19, 19, 20, 20, 18)[day.weekday()]
            planned_end = datetime.combine(day, time(closing_hour))
        expected_end = max(planned_end, datetime.fromisoformat(last_slot_end))
        assert actual_end == expected_end, (popup_id, actual_end, expected_end)
    print(f"PASS Closing times: {len(rows)} popups match their event schedule and last slot.", flush=True)


def verify_seed_replay():
    counts = mysql("""
        SELECT (SELECT COUNT(*) FROM users), (SELECT COUNT(*) FROM popups),
               (SELECT COUNT(*) FROM popup_slots), (SELECT COUNT(DISTINCT popup_id) FROM popup_slots),
               (SELECT COUNT(*) FROM flyway_dev_seed_end_time_history WHERE type = 'SQL' AND success);
    """)
    organizers, popups, slots, popups_with_slots, migrations = map(int, counts[0].split("\t"))
    assert (organizers, popups, popups_with_slots, migrations) == (25, 500, 500, 5), counts
    assert slots > popups, counts
    verify_seed_closing_times()

    checksum_query = "CHECKSUM TABLE users, popups, popup_slots, reservations, flyway_dev_seed_end_time_history EXTENDED;"
    before = mysql(checksum_query)
    assert len(before) == 5 and all(not row.endswith("\tNULL") for row in before), before
    subprocess.run(["docker", "compose", "run", "--rm", "--no-deps", "flyway-dev"], check=True)
    after = mysql(checksum_query)
    assert before == after, f"Seed replay changed existing rows or migration history: {before} -> {after}"
    print(f"PASS Flyway replay: {popups} popups, {slots} slots, {migrations} applied seed migrations; checksums unchanged.", flush=True)


if __name__ == "__main__":
    if not os.environ.get("COMPOSE_PROJECT_NAME", "").startswith("popeye-ci-seed-"):
        raise SystemExit("Run against a disposable popeye-ci-seed-* Compose project.")
    verify_seed_replay()
