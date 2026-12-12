import hashlib
import json
import unittest

from publish import (assemble, bind_install_identities, ASSETS, HERE, PHASES, ROLES, read_report,
                     role_descriptor, runtime_bindings)


class ProfileTest(unittest.TestCase):
    def setUp(self):
        self.contract = json.loads((HERE / "contract.json").read_text())
        self.digests = {name: c * 64 for name, c in
                        (("profile", "a"), ("relations", "b"), ("observation", "c"))}
        target = {"apks": [{"name": n, "sha256": h * 64}
                           for n, h in (("base.apk", "3"), ("config.xxhdpi.apk", "1"))]}
        self.profile = {"target": target, "unresolved": {}, "evidence": {}}
        for kind, keys in self.contract.items():
            self.profile[kind] = {key: f"new{index}" for index, key in enumerate(keys)}
            self.profile["evidence"][kind] = {key: "typed reference" for key in keys}
        self.relations = {"apk_sha256": ["1" * 64, "3" * 64], "status": "complete", "issues": [], "adapter_issues": [],
                          "roles": {name: role_descriptor(args[1], args[2], self.profile) for name, args in ROLES.items()}}
        roles = self.relations["roles"]
        roles.update(list_model_update="Lmodel;->update()V", list_render="Llist;->show()V")
        self.relations["chains"] = {
            "selected_pin": [roles[name] for name in ROLES if name.startswith("selected_")],
            "plain_text": [roles["plain_text_predicate"]],
            "identity": [roles["coordinate_identity_ctor"]],
            "delivery": [roles[name] for name in ("active_request", "complete", "request_proto", "keyboard_submit",
                                                  "list_model_update", "list_render")],
            "recent": [roles[name] for name in ("recent_click", "recent_dispatch", "request_origin", "execute")],
            "card": [roles[name] for name in ("card_title", "toolbar_title", "row_title",
                                              "card_builder_field", "toolbar_builder_field")],
        }
        traces = {}
        for phase in PHASES:
            traces[phase] = {
                "executions": int(phase in ("keyboard", "recent")), "faults": 0,
                "keywordExecutions": int(phase in ("keyboard", "recent")),
                "linkedCallbacks": int(phase in ("keyboard", "recent")),
                "consumedResponses": int(phase in ("keyboard", "recent")), "nullResponses": 0, "callbackError": 0,
                "linkedRecentCallbacks": int(phase == "recent"), "keyboardSubmits": int(phase == "keyboard"),
                "recentDispatches": int(phase == "recent"), "keywordEdits": int(phase == "pause"),
                "suggestionRenders": int(phase == "pause"), "suggestionClicks": int(phase == "place"),
            }
        self.observation = {"target": target, "keyword": "广州塔", "versionCode": 101, "passed": True,
                            "profileSha256": self.digests["profile"],
                            "phases": {p: {"keyword": "广州塔", "passed": True, "ui": {"passed": True}, "trace": traces[p]}
                                       for p in PHASES}}

    def pack(self):
        return assemble(self.profile, self.relations, self.observation, self.digests, self.contract)

    def test_output_binds_installed_split_set_and_evidence(self):
        self.assertEqual(self.pack()["apkSha256"], self.relations["apk_sha256"])
        self.assertEqual(self.pack()["evidenceSha256"], self.digests)

    def test_editor_observation_is_not_a_runtime_dependency(self):
        packaged = self.pack()
        self.assertIn("awnt#c()", packaged["methods"])
        self.assertIn("ayqc#c()", packaged["methods"])
        self.assertIn("crbo#w", packaged["fields"])
        self.assertNotIn("aymz", packaged["classes"])
        self.assertNotIn("aymz#b(ayps,bdor)", packaged["methods"])
        self.assertNotIn("ayyp#i", packaged["fields"])

    def test_relocated_transport_matches_its_evidence_and_existing_controls(self):
        directory = HERE.parents[1] / "docs/verification/1068905304"
        asset, _ = read_report(ASSETS / "1068905304.json")
        current, digest = read_report(directory / "transport-bindings.json")
        previous, original = read_report(directory / "static.json")
        self.assertEqual(asset["evidenceSha256"]["transport"], digest)
        self.assertEqual(asset["evidenceSha256"]["profile"], original)
        self.assertFalse(current["unresolved"])
        checks = {}
        for field, filename in (("relations", "feature-relations.json"), ("selectedPin", "selected-pin.json"),
                                ("observation", "observation.json")):
            raw = (directory / filename).read_bytes()
            self.assertEqual(asset["evidenceSha256"][field], hashlib.sha256(raw).hexdigest())
            checks[field] = json.loads(raw)
        self.assertEqual(checks["observation"]["profileSha256"], original)
        self.assertTrue(checks["observation"]["passed"])
        for role, (chain, key, signature) in ROLES.items():
            evidence = checks["selectedPin" if chain == "selected_pin" else "relations"]
            actual = role_descriptor(key, signature, current)
            self.assertEqual(evidence["roles"][role], actual, role)
            self.assertIn(actual, evidence["chain"] if chain == "selected_pin" else evidence["chains"][chain])
        for report in (previous, current):
            self.assertEqual(asset["apkSha256"], sorted(p["sha256"] for p in report["target"]["apks"]))
        for kind, bindings in runtime_bindings(current).items():
            self.assertEqual(set(current[kind]), set(self.contract[kind]))
            self.assertEqual(asset[kind], bindings)
            for key in previous[kind].keys() & current[kind].keys():
                self.assertEqual(previous[kind][key], current[kind][key], key)

    def test_fast_binding_requires_same_whole_files_and_all_signing_blocks(self):
        asset = self.pack()
        first, second = asset["apkSha256"]
        one, two = "15000:" + "a" * 64, "12345:" + "b" * 64
        bind_install_identities(asset, {first: one, second: two})
        self.assertEqual(asset["apkInstallIdentity"], sorted([one, two]))
        unsigned = self.pack()
        bind_install_identities(unsigned, {first: one, second: None})
        self.assertNotIn("apkInstallIdentity", unsigned)
        with self.assertRaisesRegex(ValueError, "differ"):
            bind_install_identities(self.pack(), {first: one})
        with self.assertRaisesRegex(ValueError, "differ"):
            bind_install_identities(self.pack(), {first: one, "0"*64: two})
        with self.assertRaisesRegex(ValueError, "signing-block"):
            bind_install_identities(self.pack(), {first: "invalid", second: two})

    def test_requires_same_public_word_in_all_controls(self):
        self.observation["phases"]["recent"]["keyword"] = "星巴克"
        with self.assertRaisesRegex(ValueError, "mixed control keywords"):
            self.pack()

    def test_rejects_missing_split(self):
        self.relations["apk_sha256"].pop()
        with self.assertRaisesRegex(ValueError, "different APK set"):
            self.pack()

    def test_rejects_missing_or_disputed_proof(self):
        self.observation["phases"]["fill"]["ui"]["passed"] = False
        with self.assertRaisesRegex(ValueError, "fill"):
            self.pack()
        self.observation["phases"]["fill"]["ui"]["passed"] = True
        self.observation["phases"]["keyboard"]["trace"]["linkedCallbacks"] = 0
        with self.assertRaisesRegex(ValueError, "keyboard"):
            self.pack()
        self.observation["phases"]["keyboard"]["trace"]["linkedCallbacks"] = 1
        self.relations["roles"]["card_builder_field"] = self.relations["roles"]["toolbar_builder_field"]
        with self.assertRaisesRegex(ValueError, "card_builder_field"):
            self.pack()

    def test_rejects_stale_observation_and_catalog(self):
        self.observation["profileSha256"] = "d" * 64
        with self.assertRaisesRegex(ValueError, "different profile"):
            self.pack()
        del self.profile["fields"]["crbo#w"]
        with self.assertRaisesRegex(ValueError, "fields"):
            self.pack()


if __name__ == "__main__":
    unittest.main()
