"""The preview callback must own the same packet sent by the online branch."""
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from dex import DexClass, DexField, DexMethod
from relations import MissingEvidence, descriptor
from route_transport import literal_calls, online_dispatch, preview_envelope, summary_cache


class DirectionsDispatchTest(unittest.TestCase):
    def setUp(self):
        self.dispatch = ("Lservice;", "send", ("Lpacket;",), "Lhandle;")
        self.callback = ("Lowner;", "online", "Lsubscriber;")
        factory = ("Lfactory;", "create", ("Lrequest;", "Z", "Z", "J", "Lsubscriber;", "Z"), "Lpacket;")
        self.rows = [
            (0, 0x54, "field", self.callback, (6, 11)),
            (2, 0x74, "call", factory, tuple(range(8))),
            (5, 0x0c, "", None, (2,)),
            (6, 0x54, "field", ("Lowner;", "network", "Lservice;"), (1, 11)),
            (8, 0x6e, "call", self.dispatch, (1, 2)),
        ]
        fetch = DexMethod("Lowner;", "plan", ("Lquery;",), "V", 1, 0, None)
        lookup = DexMethod("Lowner;", "now", (), "Lstate;", 1, 0, None)
        self.state = DexClass("Lstate;", "Ljava/lang/Object;", (), 1,
                              [DexField("Lstate;", "message", "Lrequest;", 17),
                               DexField("Lstate;", "selection", "Lquery;", 17)], [])
        owner = DexClass("Lowner;", "Ljava/lang/Object;", (), 1, [], [fetch, lookup])
        self.index = SimpleNamespace(classes={owner.name: owner, self.state.name: self.state},
                                     anchor=Mock(return_value={fetch}))

    def resolve(self):
        with patch("route_transport.insns", return_value=self.rows):
            return preview_envelope(self.index, "Lrequest;", descriptor(self.dispatch))

    def test_shared_envelope_and_current_preview(self):
        binding = self.resolve()
        self.assertEqual(binding["onlineSubscriber"], descriptor(self.callback))
        self.assertEqual(binding["currentSelection"], "Lstate;->selection:Lquery;")
        self.assertEqual(binding["currentRequest"], "Lstate;->message:Lrequest;")
        self.rows[3] = (*self.rows[3][:4], (2, 11))
        with self.assertRaisesRegex(ValueError, "packet was replaced"):
            self.resolve()

    def test_ambiguous_state_and_unrelated_callback_rejected(self):
        self.state.fields.append(DexField("Lstate;", "other", "Lrequest;", 17))
        with self.assertRaises(MissingEvidence):
            self.resolve()
        self.state.fields.pop()
        self.rows[0] = (0, 0x54, "field", ("Lother;", "online", "Lsubscriber;"), (6, 11))
        with self.assertRaisesRegex(ValueError, "subscriber"):
            self.resolve()

    def test_dispatch_consumes_the_typed_body_and_callback(self):
        packet, callback = "Lpacket;", "Lwrapper;"
        body, sink = (packet, "request", "Lrequest;"), (packet, "sink", "Llistener;")
        fields = [DexField(*body, 17), DexField(*sink, 17)]
        self.index.classes.update({packet: SimpleNamespace(fields=fields), "Lhandle;": object(),
                                   callback: SimpleNamespace(interfaces=["Llistener;"])})
        self.index.methods = {self.dispatch: "send"}
        inputs = {body, sink}

        def get(method, kind):
            return inputs if method == "send" else {self.rows[1][3], self.dispatch}

        with patch("route_transport.refs", side_effect=get):
            find = lambda: online_dispatch(self.index, body[2], SimpleNamespace(owner=callback))
            self.assertEqual(find(), (self.dispatch, body, sink))
            inputs.remove(sink)
            with self.assertRaisesRegex(ValueError, "does not read"):
                find()
            fields.append(DexField(packet, "also", body[2], 17))
            with self.assertRaises(MissingEvidence):
                find()

    def test_summary_read_must_reach_the_comparison(self):
        selection = self.resolve()
        reader = ("Lstate;", "level", (), "Ldetail;")
        detail = ("Lquery;", "mode", "Ldetail;")
        field = ("Lstate;", "selection", "Lquery;")
        init = SimpleNamespace(name="<clinit>")
        self.index.methods = {reader: "read"}
        self.index.classes["Lquery;"] = SimpleNamespace(fields=[DexField(*detail, 17)])
        self.index.classes["Ldetail;"] = SimpleNamespace(methods=[init])
        self.index.anchor = Mock(return_value={"click"})
        summary = ("Ldetail;", "one", "Ldetail;")
        branch = [(0, 0x6e, "call", reader, (3,)), (3, 0x0c, "", None, (6,)),
                  (4, 0x62, "field", summary, (7,)), (6, 0x32, "", None, (6, 7))]
        init_code = [(0, 0x1a, "string", "SUMMARY", (1,)), (3, 0x69, "field", summary, (0,))]

        def get(method, kind):
            if method == "click":
                return {reader}
            if method == "read":
                return {field, detail}
            return {"SUMMARY", "MIXED"}

        with patch("route_transport.refs", side_effect=get), patch(
                "route_transport.insns", side_effect=lambda m: branch if m == "click" else init_code):
            self.assertEqual(summary_cache(self.index, selection)["requestDetail"], descriptor(detail))
            branch[3] = (*branch[3][:4], (5, 7))
            with self.assertRaisesRegex(ValueError, "cache decision"):
                summary_cache(self.index, selection)
            branch[3] = (*branch[3][:4], (6, 7))
            init_code[0] = (0, 0x1a, "string", "STEPS", (1,))
            with self.assertRaisesRegex(ValueError, "SUMMARY"):
                summary_cache(self.index, selection)

    def test_action_must_use_the_literal_register(self):
        predicate = ("Lgate;", "upgrade", ("Ltrip;", "I"), "Z")
        call = (1, 0x71, "call", predicate, (5, 4))
        for register in (4, 8):
            with patch("route_transport.insns", return_value=[(0, 0x12, "const", 2, (register,)), call]):
                if register == 4:
                    self.assertEqual([2], list(literal_calls(None, predicate)))
                else:
                    with self.assertRaisesRegex(ValueError, "unverified caller"):
                        list(literal_calls(None, predicate))
