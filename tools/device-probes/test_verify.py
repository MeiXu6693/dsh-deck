"""Offline regressions for AndroidJUnitRunner result handling."""
import unittest

from verify import check_results


class InstrumentationResults(unittest.TestCase):
    def setUp(self):
        info = "INSTRUMENTATION_STATUS: class=Suite\nINSTRUMENTATION_STATUS: test=example\n"
        self.output = (
            f"{info}INSTRUMENTATION_STATUS_CODE: 1\n"
            "INSTRUMENTATION_STATUS: deckStage=ready\nINSTRUMENTATION_STATUS_CODE: 2\n"
            f"{info}INSTRUMENTATION_STATUS_CODE: 0\n"
            "INSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1"
        )

    def test_one_complete_result_with_progress(self):
        self.assertEqual(["example"], check_results(self.output, "Suite"))

    def test_exit_or_summary_alone_cannot_pass(self):
        for wrong in (
            self.output.replace("Suite", "Wrong"),
            self.output.replace("CODE: 0", "CODE: -3"),
            self.output.replace("CODE: 0", "CODE: -2"),
            self.output.replace("CODE: 0", "CODE: 2"),
            self.output.replace("1 test", "2 tests"),
            self.output.replace("INSTRUMENTATION_CODE: -1", ""),
            "OK (0 tests)\nINSTRUMENTATION_CODE: -1",
        ):
            with self.subTest(wrong=wrong), self.assertRaises(ValueError):
                check_results(wrong, "Suite")
