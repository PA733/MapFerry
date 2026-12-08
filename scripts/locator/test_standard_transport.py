"""A matching prototype alone cannot establish which handle or request receives completion."""
import unittest
from unittest.mock import Mock

from relations import MissingEvidence
from standard_transport import callback_forwarder, ends_before_callback, mode_edges, publication


class StandardTransportTest(unittest.TestCase):
    def test_native_success_honors_same_stopped_flag_as_cancel(self):
        stopped = ("Lhandle;", "done", "Z")
        holder = ("Lhandle;", "recipient", "Lcallback;")
        callback = ("Lcallback;", "complete", ("Lresponse;", "Lstatus;", "Z"), "V")
        # Success path stores true then calls the recipient with the incoming response.
        # Already stopped jumps over the store and the callback to return-void.
        ops = [(0, 0x12, "const", 1), (1, 0x55, "field", stopped), (3, 0x38, "", None),
               (5, 0x1e, "", None), (6, 0x28, "", None), (7, 0x5c, "field", stopped),
               (9, 0x54, "field", holder), (11, 0x12, "const", 0), (12, 0x12, "const", 0),
               (13, 0x72, "call", callback), (16, 0x1e, "", None), (17, 0xe, "", None)]
        units = [0x1112, 0x3055, 0, 0x38, 4, 0x031e, 0x0b28, 0x315c, 0, 0x3054, 0, 0x0112, 0x0212,
                 0x4072, 0, 0x2140, 0x031e, 0xe]
        method = Mock()
        method.instruction_offsets.return_value = ops
        method.code_units.return_value = (5, 2, units)
        self.assertTrue(ends_before_callback(method, stopped, holder, callback))
        for i, wrong in [(4, 6), (6, 0x0328), (7, 0x305c), (15, 0x2120)]:
            bad = units.copy()
            bad[i] = wrong
            method.code_units.return_value = (5, 2, bad)
            with self.subTest(i=i):
                self.assertFalse(ends_before_callback(method, stopped, holder, callback))

    def test_starts_the_handle_just_published(self):
        factory = ("Lfactory;", "create", (), "Lhandle;")
        active = ("Lmanager;", "handle", "Ltransport;")
        start = ("Ltransport;", "start", (), "V")
        body = [(0, 0x6e, "call", factory, (2,)),
                (3, 0x0c, "", None, (0,)),
                (4, 0x5b, "field", active, (0, 1)),
                (6, 0x54, "field", active, (2, 1)),
                (8, 0x72, "call", start, (2,))]
        self.assertEqual(publication(body, factory, active, start), (0, 4, 8))
        for i, wrong in [(2, (0, 3)), (2, (4, 1)), (4, (0,))]:
            with self.subTest(i=i, wrong=wrong):
                bad = body.copy()
                bad[i] = (*body[i][:4], wrong)
                with self.assertRaises(MissingEvidence):
                    publication(bad, factory, active, start)

    def test_owner_read_cannot_overwrite_response_register(self):
        field = ("Lcallback;", "owner", "Lmanager;")
        complete = ("Lmanager;", "finish", ("Lresponse;", "Lstatus;", "Z"), "V")
        method = Mock()
        for destination in (0, 1):
            # Four incoming registers: this, response, status, flag.
            units = [0x54 | (destination << 8), 0, 0x406e, 0, 0x3210 | destination, 0x000e]
            method.code_units.return_value = (4, 4, units)
            method.instruction_offsets.return_value = [
                (0, 0x54, "field", field), (2, 0x6e, "call", complete), (5, 0x0e, "", None)]
            self.assertEqual(callback_forwarder(method, field, complete), destination == 0)

    def test_offline_mode_and_false_network_gate_skip_the_same_path(self):
        mode = ("Lhandle;", "mode", "I")
        gate = ("Lhandle;", "gate", "Lpolicy;")
        policy = ("Lpolicy;", "online", (), "Z")
        ops = [(0, 0x52, "field", mode), (2, 0x12, "const", 2), (3, 0x33, "", None),
               (5, 0x0e, "", None), (6, 0x12, "const", 3), (7, 0x32, "", None),
               (9, 0x54, "field", gate), (11, 0x72, "call", policy), (14, 0xa, "", None),
               (15, 0x38, "", None), (17, 0x0e, "", None), (18, 0x0e, "", None)]
        units = [0x7152, 0, 0x2212, 0x2133, 3, 0xe, 0x3312, 0x3132, 11, 0x7154,
                 0, 0x1072, 0, 1, 0x010a, 0x0138, 3, 0xe, 0xe]
        method = Mock()
        method.instruction_offsets.return_value = ops
        method.code_units.return_value = (8, 1, units)
        field, call, online, mixed, local = mode_edges(method, mode)
        self.assertEqual((field, call), (gate, policy))
        self.assertEqual([arm[0][0] for arm in (online, mixed, local)], [5, 17, 18])
        # Reject reading the wrong mode register, calling on another object, testing a
        # different boolean register, or treating network-disabled as a different arm.
        for i, wrong in [(3, 0x2033), (13, 0), (15, 0x0238), (16, 2)]:
            bad = units.copy()
            bad[i] = wrong
            method.code_units.return_value = (8, 1, bad)
            with self.subTest(i=i), self.assertRaises(MissingEvidence):
                mode_edges(method, mode)


if __name__ == "__main__":
    unittest.main()
