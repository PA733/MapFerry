import unittest

from history_reader import place_card_route
from relations import MissingEvidence


class HistoryCardTest(unittest.TestCase):
    def test_same_card_arguments_reach_launcher(self):
        build = ("Lbuilder;", "build", (), "Lplace;")
        assign = ("Largs;", "setPlace", ("Lplace;",), "V")
        launch = ("Lscreen;", "show", ("Largs;", "Z"), "V")
        setter = ("Lbuilder;", "setId", ("Ljava/lang/String;",), "V")
        body = [
            (-3, 0x6e, "call", setter, (3, 1)),
            (0, 0x6e, "call", build, (3,)),
            (3, 0x0c, None, None, (1,)),
            (4, 0x6e, "call", assign, (4, 1)),
            (7, 0x12, "const", 1, (2,)),
            (8, 0x6e, "call", launch, (5, 4, 2)),
        ]
        self.assertEqual(place_card_route(body, setter), (build, assign, launch))
        body[4] = (7, 0x12, "const", 0, (4,))
        with self.assertRaises(MissingEvidence):
            place_card_route(body, setter)
