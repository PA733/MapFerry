import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch

from relations import MissingEvidence
from request_destination import _current_request_reaches_execute, _subscriber_start


class RequestDestinationTest(unittest.TestCase):
    def test_subscriber_request_register_reaches_manager(self):
        current = ("Lsubscriber;", "current", (), "Lrequest;")
        execute = ("Lmanager;", "execute", ("Lrequest;",), "V")
        get = (0, 0x6e, "call", current, (2,))
        result = (3, 0x0c, "", None, (1,))
        submit = (4, 0x6e, "call", execute, (3, 1))
        self.assertTrue(_current_request_reaches_execute([get, result, submit], 0, current, execute))
        replaced = (4, 0x07, "", None, (1, 5))
        self.assertFalse(_current_request_reaches_execute([get, result, replaced, submit], 0, current, execute))
        unrelated = (4, 0x6e, "call", execute, (3, 6))
        self.assertFalse(_current_request_reaches_execute([get, result, unrelated], 0, current, execute))

    def test_streaming_start_must_use_the_published_subscriber(self):
        current = ("Lsubscriber;", "current", (), "Lrequest;")
        start = ("Lsubscriber;", "start", ("Lfragment;",), "V")
        execute = ("Lmanager;", "execute", ("Lrequest;",), "V")
        receiver = Mock()
        receiver.code_units.return_value = (6, 2, [])
        ix = SimpleNamespace(methods={start: receiver})
        assign = (0, 0x5b, "field", ("Lsubscriber;", "c", "Lref;"), (0, 5))
        call = (2, 0x6e, "call", start, (5, 1))
        rows = [(0, 0x6e, "call", current, (4,)), (3, 0x0c, "", None, (1,)),
                (4, 0x6e, "call", execute, (3, 1))]
        with patch("request_destination.refs", return_value={"SearchStreamingOrchestratorImpl.start"}), \
                patch("request_destination.insns", return_value=rows):
            self.assertEqual(start, _subscriber_start(ix, [assign, call], 0, current, execute))
            for bad in [[assign, (2, 0x6e, "call", start, (6, 1))],
                        [assign, (1, 0x07, "", None, (5, 0)), call]]:
                with self.assertRaises(MissingEvidence):
                    _subscriber_start(ix, bad, 0, current, execute)
            rows[0] = (0, 0x6e, "call", current, (5,))
            with self.assertRaises(MissingEvidence):
                _subscriber_start(ix, [assign, call], 0, current, execute)
