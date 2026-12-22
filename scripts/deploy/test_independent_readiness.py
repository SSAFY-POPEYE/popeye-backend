"""Regression tests for the startup probe used by the independent queue rehearsal."""
import unittest
from unittest.mock import Mock, patch

import check_independent as rehearsal


class ReadinessTests(unittest.TestCase):
    def probe(self):
        return rehearsal.request(12345, "/actuator/health", 200)["status"] == "UP"

    @patch("check_independent.http.client.HTTPConnection")
    def test_startup_waits_for_healthy_response_after_503(self, connection):
        response = connection.return_value.getresponse
        response.side_effect = [
            Mock(status=503, read=lambda: b'{"status":"DOWN"}'),
            Mock(status=200, read=lambda: b'{"status":"UP"}'),
        ]
        rehearsal.wait(self.probe, seconds=2)
        self.assertEqual(response.call_count, 2)

    @patch("check_independent.http.client.HTTPConnection")
    def test_persistent_503_times_out(self, connection):
        connection.return_value.getresponse.return_value = Mock(status=503, read=lambda: b'{"status":"DOWN"}')
        with self.assertRaises(TimeoutError):
            rehearsal.wait(self.probe, seconds=0.05)

    @patch("check_independent.http.client.HTTPConnection")
    def test_unexpected_reservation_503_still_fails_immediately(self, connection):
        connection.return_value.getresponse.return_value = Mock(status=503, read=lambda: b'{}')
        with self.assertRaises(AssertionError):
            rehearsal.request(12345, "/api/popups/1/reservations", 201, {})


if __name__ == "__main__":
    unittest.main()
