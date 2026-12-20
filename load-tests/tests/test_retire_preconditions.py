"""Protected rights must be rejected before hiding a fixture in MySQL."""
import json
import tempfile
import unittest

import test_review_safety as fixtures


class RetirementPreconditionTests(unittest.TestCase):
    def scenario(self, ticket):
        helper = fixtures.RetirementTests('test_database_commit_precedes_redis_mutation')
        db, _ = fixtures.database_fixture()
        redis = helper.redis()
        redis.smembers.return_value = {'ticket'}
        redis.hget.return_value = json.dumps(ticket)
        return helper, db, redis

    def test_entered_right_is_rejected_before_database_commit(self):
        helper, db, redis = self.scenario(dict(id='ticket', popup='42', entryId='entry'))
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError): helper.invoke(directory, db, redis)
        db.commit.assert_not_called()
        redis.eval.assert_not_called()

    def test_pending_claim_is_rejected_before_database_commit(self):
        helper, db, redis = self.scenario(dict(id='ticket', popup='42', pending=True))
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError): helper.invoke(directory, db, redis)
        db.commit.assert_not_called()
        redis.eval.assert_not_called()


if __name__ == '__main__': unittest.main()
