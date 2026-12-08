import unittest

from request_destination import _current_request_reaches_execute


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
