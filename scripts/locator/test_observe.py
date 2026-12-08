import unittest
from observe import observe_passed, scan_profile


def sample(**overrides):
    t = dict(faults=0, executions=0, keywordExecutions=0, linkedCallbacks=0,
             linkedRecentCallbacks=0, keyboardSubmits=0, recentDispatches=0,
             keywordEdits=0, suggestionRenders=0, suggestionClicks=0,
             consumedResponses=0, nullResponses=0, callbackError=0)
    t.update(overrides)
    return t


class DiscoveryControls(unittest.TestCase):
    def test_java_scanner_properties_are_identity_bound_and_require_unique_count(self):
        digest = "0a" * 32
        report = scan_profile((f"apkSha256={digest}\nversionCode=123\n" +
                               r"count.method.awnr\#e(awmp)=1" + "\n" +
                               r"method.awnr\#e(awmp)=go" + "\n" +
                               r"count.field.crbo\#w=2" + "\n" +
                               r"field.crbo\#w=x" + "\n").encode("ascii"))
        self.assertEqual(report["versionCode"], 123)
        self.assertEqual(report["target"]["apks"], [{"sha256": digest}])
        self.assertEqual(report["methods"], {"awnr#e(awmp)": "go"})
        self.assertEqual(report["fields"], {})

    def matches(self, phase, **kw):
        return observe_passed(phase, {"passed": True}, sample(**kw))

    def test_keyboard_needs_correlated_callback(self):
        positive = dict(keyboardSubmits=1, executions=1, keywordExecutions=1, consumedResponses=1)
        self.assertFalse(self.matches("keyboard", **positive))
        self.assertTrue(self.matches("keyboard", **positive, linkedCallbacks=1))

    def test_recent_click_needs_matching_origin_on_completed_request(self):
        recent = dict(recentDispatches=1, executions=1, keywordExecutions=1, linkedCallbacks=1,
                      consumedResponses=1)
        self.assertFalse(self.matches("recent", **recent))
        self.assertTrue(self.matches("recent", **recent, linkedRecentCallbacks=1))

    def test_missing_ui_and_duplicate_dispatch_fail(self):
        complete = sample(recentDispatches=1, executions=1, keywordExecutions=1,
                          linkedCallbacks=1, linkedRecentCallbacks=1)
        self.assertFalse(observe_passed("recent", {"passed": False}, complete))
        complete["executions"] += 1
        self.assertFalse(observe_passed("recent", {"passed": True}, complete))

    def test_negative_controls_require_ui_and_exclude_text_execution(self):
        self.assertFalse(self.matches("pause"))
        self.assertTrue(self.matches("pause", keywordEdits=1, suggestionRenders=2))
        self.assertFalse(self.matches("fill", executions=1))
        self.assertTrue(self.matches("fill"))
        self.assertFalse(self.matches("place", executions=1, suggestionClicks=1, keywordExecutions=1))
        self.assertTrue(self.matches("place", suggestionClicks=1))

    def test_empty_response_needs_actual_consumption_and_a_terminal_ui(self):
        phase = sample(keyboardSubmits=1, executions=1, keywordExecutions=1, linkedCallbacks=1)
        self.assertFalse(observe_passed("keyboard", {"passed": True}, phase))
        phase.update(consumedResponses=1, emptyRowResponses=1)
        self.assertTrue(observe_passed("keyboard", {"passed": True, "emptySearchResults": True}, phase))
        phase.update(nullResponses=1)
        self.assertFalse(observe_passed("keyboard", {"passed": True}, phase))

    def test_probe_fault_never_passes(self):
        self.assertFalse(self.matches("fill", faults=1))
