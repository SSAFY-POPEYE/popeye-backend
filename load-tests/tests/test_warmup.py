import hashlib
import os
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from lib import warmup


class WarmupTest(unittest.TestCase):
    def setUp(self):
        self.config = dict(route='deployed', target_url='https://test.invalid',
                           core_url='https://test.invalid', queue={'worker_enabled': True})
        self.series = [
            dict(metric=dict(instance=op, operation=op, result=result), values=[[95, '0'], [100, '0']])
            for op in ('ticket', 'reservation') for result in ('success', 'rejected', 'error')
        ]

    def test_guard_rejects_missing_consent_wrong_target_and_missing_monitor(self):
        for env in [{}, {'LT_ALLOW_FIXTURES': '1', 'LT_WARMUP_TARGET': 'https://other.invalid'},
                    {'LT_ALLOW_FIXTURES': '1', 'LT_WARMUP_TARGET': self.config['target_url']}]:
            with patch.dict(os.environ, env, clear=True), self.assertRaises(ValueError):
                warmup.settings(self.config)

    def test_both_success_counters_must_advance_and_be_scraped(self):
        before = warmup.samples(self.series, {'ticket', 'reservation'}, 100)
        self.assertFalse(warmup.observed(before, before))
        for series in self.series:
            series['values'].append([105, '0'])
        for i in (0, 3):
            self.series[i]['values'][-1] = [105, '1']
            after = warmup.samples(self.series, {'ticket', 'reservation'}, 105)
            self.assertEqual(warmup.observed(before, after), i == 3)

    def test_missing_stale_or_incomplete_samples_stop_measurement(self):
        self.assertIsNone(warmup.samples(self.series, {'ticket', 'reservation', 'missing'}, 100))
        self.assertIsNone(warmup.samples(self.series, {'ticket', 'reservation'}, 130))
        self.assertIsNone(warmup.samples(self.series[1:], {'ticket', 'reservation'}, 100))
        self.series[0]['values'].pop()
        self.assertIsNone(warmup.samples(self.series, {'ticket', 'reservation'}, 100))

    def test_only_isolated_deployment_with_enabled_worker_and_consent(self):
        env = dict(LT_ALLOW_FIXTURES='1', LT_WARMUP_TARGET=self.config['target_url'],
                   LT_PROMETHEUS_URL='http://monitor:9090')
        with patch.dict(os.environ, env, clear=True):
            self.assertEqual(warmup.settings(self.config), env['LT_PROMETHEUS_URL'])
            with self.assertRaises(ValueError):
                warmup.settings(dict(self.config, queue={'worker_enabled': False}))

    def test_rejects_live_host_in_either_url_regardless_of_case_port_or_trailing_dot(self):
        digest = hashlib.sha256(b'live.invalid').hexdigest()
        with patch.object(warmup, 'LIVE_HOST_SHA256', digest):
            for key in ('target_url', 'core_url'):
                with self.subTest(key=key), self.assertRaisesRegex(ValueError, 'live service'):
                    warmup.check_target({**self.config, key: 'https://LIVE.invalid.:443'})

    def test_direct_without_monitor_is_local_only(self):
        with patch.dict(os.environ, {}, clear=True):
            with self.assertRaises(ValueError):
                warmup.settings(dict(self.config, route='direct'))
            self.assertIsNone(warmup.settings(dict(self.config, route='direct',
                target_url='http://localhost:8081', core_url='http://127.0.0.1:8080')))

    def test_mixed_operations_on_a_single_instance_are_incomplete(self):
        self.series[0]['metric']['operation'] = 'reservation'
        self.assertIsNone(warmup.samples(self.series, {'ticket', 'reservation'}, 100))

    def test_deployed_run_needs_separate_fixture_and_minimum_delay(self):
        plan = dict(config=self.config, popup_id=2, start_ms=100000)
        good = dict(popup_id='1', verified_ms=35000, targets=2)
        warmup.check_plan(dict(plan, warmup=good))
        for proof in [None, dict(good, verified_ms=35001), dict(good, popup_id='2'), dict(good, targets=1)]:
            with self.assertRaises(ValueError):
                warmup.check_plan(dict(plan, warmup=proof))
