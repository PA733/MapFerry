import unittest

from history_identity import variant
from relations import MissingEvidence


class HistoryRecordTest(unittest.TestCase):
    def test_discriminant_and_location_share_an_envelope(self):
        data = ('Lrecord;', 'value', 'Ljava/lang/Object;')
        case = ('Lrecord;', 'kind', 'I')
        body = [
            (0, 0x1f, 'type', 'Lplace;', (1,)),
            (2, 0x5b, 'field', data, (1, 2)),
            (4, 0x12, 'const', 4, (3,)),
            (5, 0x59, 'field', case, (3, 2)),
        ]
        self.assertEqual(variant(body, 'Lrecord;', 'Lplace;', 4), (data, case))
        with self.assertRaises(MissingEvidence):
            variant(body, 'Lrecord;', 'Lplace;', 5)
        with self.assertRaises(MissingEvidence):
            variant(body[:1] + [(1, 0x07, None, None, (1, 5))] + body[1:], 'Lrecord;', 'Lplace;', 4)
        body[-1] = (5, 0x59, 'field', case, (3, 7))
        with self.assertRaises(MissingEvidence):
            variant(body, 'Lrecord;', 'Lplace;', 4)
