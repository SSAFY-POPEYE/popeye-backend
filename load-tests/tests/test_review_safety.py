"""Regression contracts for private files and fixture retirement."""
import contextlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from argparse import Namespace
from unittest.mock import MagicMock, patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import loadtest
from lib import infrastructure


def database_fixture():
    db = MagicMock()
    db.__enter__.return_value = db
    cur = db.cursor.return_value.__enter__.return_value
    cur.fetchone.side_effect = [dict(name='LT-review', owner_id=1), dict(n=0)]
    return db, cur


class PrivateFileTests(unittest.TestCase):
    def test_windows_acl_removes_inheritance_and_grants_current_sid(self):
        sid = 'S-1-5-21-123-456-789-1001'
        with patch.object(infrastructure, '_current_user_sid', return_value=sid), \
                patch.object(infrastructure.subprocess, 'run') as run:
            infrastructure._windows_private_file(Path('accounts.json'))
        arguments = run.call_args.args[0]
        self.assertIn('/inheritance:r', arguments)
        self.assertIn('/grant:r', arguments)
        self.assertIn('*' + sid + ':(F)', arguments)
        self.assertTrue(run.call_args.kwargs['check'])

    def test_windows_acl_failure_is_not_ignored(self):
        with patch.object(infrastructure, '_current_user_sid', return_value='S-1-5-21-1001'), \
                patch.object(infrastructure.subprocess, 'run', side_effect=subprocess.CalledProcessError(1, 'icacls')):
            with self.assertRaises(OSError):
                infrastructure._windows_private_file(Path('accounts.json'))

    def test_protection_happens_before_secret_is_written(self):
        protected = []
        def protect(path):
            self.assertEqual(b'', Path(path).read_bytes())
            protected.append(path)
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'accounts.json'
            with patch.object(infrastructure, '_protect_private_file', side_effect=protect):
                infrastructure.write_json(output, dict(accessToken='dummy-test-value'), private=True)
            self.assertEqual('dummy-test-value', json.loads(output.read_text())['accessToken'])
            self.assertEqual(1, len(protected))

    def test_protection_failure_keeps_old_output_and_removes_empty_temporary(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'accounts.json'
            output.write_text('old-output', encoding='utf-8')
            with patch.object(infrastructure, '_protect_private_file', side_effect=OSError('denied')):
                with self.assertRaises(OSError):
                    infrastructure.write_json(output, dict(accessToken='dummy-test-value'), private=True)
            self.assertEqual('old-output', output.read_text())
            self.assertEqual([output], list(Path(directory).iterdir()))


class RetirementTests(unittest.TestCase):
    def invoke(self, directory, db, redis):
        audit = Path(directory) / 'audit'
        audit.mkdir(exist_ok=True)
        (audit / 'audit.json').write_text('{}', encoding='utf-8')
        plan = dict(run_id='review', owner_id='1', popup_id='42', generation='generation')
        with patch.dict(os.environ, {'LT_ALLOW_FIXTURES': '1'}), \
                patch.object(loadtest, 'verify_plan', return_value=plan), \
                patch.object(loadtest, 'database', return_value=db), \
                patch.object(loadtest, 'redis_connection', return_value=redis), \
                contextlib.redirect_stdout(io.StringIO()):
            loadtest.retire(Namespace(directory=directory))

    def redis(self):
        r = MagicMock()
        r.get.return_value = 'generation'
        r.scard.return_value = 0
        r.sscan_iter.return_value = iter([])
        return r

    def test_failed_database_commit_never_mutates_redis(self):
        db, _ = database_fixture()
        db.commit.side_effect = RuntimeError('commit failed')
        r = self.redis()
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(RuntimeError): self.invoke(directory, db, r)
        r.eval.assert_not_called()

    def test_database_commit_precedes_redis_mutation(self):
        db, _ = database_fixture(); r = self.redis(); order = []
        db.commit.side_effect = lambda: order.append('commit')
        r.eval.side_effect = lambda *args: order.append('redis')
        with tempfile.TemporaryDirectory() as directory:
            self.invoke(directory, db, r)
        self.assertEqual(['commit', 'redis'], order)

    def test_leftover_popup_slots_fail_retirement(self):
        db, _ = database_fixture(); r = self.redis(); r.scard.return_value = 1
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError): self.invoke(directory, db, r)

    def test_leftover_global_member_fails_retirement(self):
        db, _ = database_fixture(); r = self.redis()
        r.sscan_iter.return_value = iter(['42|leftover-ticket'])
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError): self.invoke(directory, db, r)


class SeedTests(unittest.TestCase):
    def test_seed_reuses_accounts_without_deprecated_values_function(self):
        db, cur = database_fixture()
        fake_bcrypt = MagicMock()
        fake_bcrypt.hashpw.return_value = b'dummy-bcrypt-value'
        response = (200, dict(code='LOGIN_COMPLETED', data=dict(member=dict(memberId='1'), accessToken='dummy-test-value')))
        with tempfile.TemporaryDirectory() as directory:
            args = Namespace(config=str(ROOT / 'config' / 'smoke.json'), count=1, namespace='review',
                             output=str(Path(directory) / 'accounts.json'))
            with patch.dict(os.environ, {'LT_ALLOW_FIXTURES': '1', 'LT_TEST_PASSWORD': 'ExampleTest123'}), \
                    patch.dict(sys.modules, {'bcrypt': fake_bcrypt}), \
                    patch.object(loadtest, 'database', return_value=db), \
                    patch.object(loadtest, 'request_json', return_value=response), \
                    patch.object(loadtest, 'verify_accounts'), patch.object(loadtest, 'write_json'), \
                    contextlib.redirect_stdout(io.StringIO()):
                loadtest.prepare(args)
        sql = cur.executemany.call_args.args[0]
        self.assertNotIn('VALUES(email)', sql)


if __name__ == '__main__': unittest.main()
