"""Tool-only contracts. Existing backend tests are not changed."""
import copy
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from lib.contract import validate_config, partition, judge, percentile


def config():
    return dict(target_url='http://localhost:8081', core_url='http://localhost:8080',
                route='direct', rate=10, duration_seconds=10, node_count=1,
                preallocated_vus=10, max_vus=20, request_timeout_seconds=5,
                graceful_stop_seconds=10,
                queue=dict(worker_enabled=True, global_capacity=2, popup_capacity=2,
                           call_batch_size=2, worker_interval_seconds=1))


def events(n=100, elapsed=10):
    return [dict(index=i, memberId=str(i + 1), popupId='42', ticketId=f'ticket-{i}',
                 number=i + 1, status=201, code='QUEUE_WAITING', ok=True,
                 startedMs=100000 + i * 100, finishedMs=100000 + i * 100 + elapsed,
                 elapsedMs=elapsed) for i in range(n)]


class ContractTests(unittest.TestCase):
    def test_valid_config(self):
        self.assertEqual(10, validate_config(config())['rate'])

    def test_nonpositive_rate_rejected(self):
        c = config(); c['rate'] = 0
        with self.assertRaises(ValueError): validate_config(c)

    def test_boolean_rate_rejected(self):
        c = config(); c['rate'] = True
        with self.assertRaises(ValueError): validate_config(c)

    def test_fractional_duration_rejected(self):
        c = config(); c['duration_seconds'] = 1.5
        with self.assertRaises(ValueError): validate_config(c)

    def test_credentials_in_url_rejected(self):
        c = config(); c['target_url'] = 'http://user:secret@example.test'
        with self.assertRaises(ValueError): validate_config(c)

    def test_prefix_in_base_url_rejected(self):
        c = config(); c['target_url'] += '/api'
        with self.assertRaises(ValueError): validate_config(c)

    def test_insufficient_vus_rejected(self):
        c = config(); c['max_vus'] = 1
        with self.assertRaises(ValueError): validate_config(c)

    def test_grace_shorter_than_timeout_rejected(self):
        c = config(); c['graceful_stop_seconds'] = 1
        with self.assertRaises(ValueError): validate_config(c)

    def test_queue_settings_required(self):
        c = config(); del c['queue']
        with self.assertRaises(ValueError): validate_config(c)

    def test_partition_uneven_rate_and_accounts_have_no_overlap(self):
        nodes = partition(11, 10, 3)
        self.assertEqual([4, 4, 3], [n['rate'] for n in nodes])
        self.assertEqual([0, 40, 80], [n['offset'] for n in nodes])
        self.assertEqual(110, sum(n['count'] for n in nodes))

    def test_more_nodes_than_rate_rejected(self):
        with self.assertRaises(ValueError): partition(2, 10, 3)

    def test_small_success_is_not_lt01(self):
        r = judge(events(), config(), dict(passed=True), start_ms=100000)
        self.assertEqual('PASS', r['verdict'])
        self.assertFalse(r['lt01_achieved'])

    def test_existing_ticket_200_fails(self):
        data = events(); data[0]['status'] = 200
        self.assertEqual('FAIL', judge(data, config(), dict(passed=True), start_ms=100000)['verdict'])

    def test_service_busy_cannot_be_success(self):
        data = events(); data[0].update(status=503, code='SERVICE_BUSY', ok=False)
        self.assertEqual('FAIL', judge(data, config(), dict(passed=True), start_ms=100000)['verdict'])

    def test_one_missing_request_is_invalid_load(self):
        r = judge(events()[:-1], config(), dict(passed=True), start_ms=100000)
        self.assertEqual('INVALID', r['verdict'])

    def test_duplicate_member_is_invalid_load(self):
        data = events(); data[1]['memberId'] = data[0]['memberId']
        self.assertEqual('INVALID', judge(data, config(), dict(passed=True), start_ms=100000)['verdict'])

    def test_start_outside_shared_window_is_invalid(self):
        data = events(); data[0]['startedMs'] = 110000
        self.assertEqual('INVALID', judge(data, config(), dict(passed=True), start_ms=100000)['verdict'])

    def test_exactly_one_second_p99_fails(self):
        self.assertEqual('FAIL', judge(events(elapsed=1000), config(), dict(passed=True), start_ms=100000)['verdict'])

    def test_audit_missing_cannot_pass(self):
        self.assertEqual('INCOMPLETE', judge(events(), config(), start_ms=100000)['verdict'])

    def test_failed_audit_fails(self):
        self.assertEqual('FAIL', judge(events(), config(), dict(passed=False), start_ms=100000)['verdict'])

    def test_global_percentile_uses_samples(self):
        self.assertEqual(1, percentile([1] * 999 + [1000], .99))


if __name__ == '__main__':
    unittest.main()
