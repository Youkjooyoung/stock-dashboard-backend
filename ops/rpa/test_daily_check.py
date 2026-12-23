import unittest

from daily_check import START_TITLE, classify, days_label, notices_to_post


def gap(bas_dt, count, missing):
    return {"basDt": bas_dt, "count": count, "ratio": 1.0 if not missing else 0.0, "missing": missing}


class ClassifyTest(unittest.TestCase):

    def test_재수집_뒤_정상이면_복구_요청_오류면_실패_요청은_됐는데_0건이면_휴장일(self):
        missing = ["20261222", "20261223", "20261225"]
        after = [gap("20261222", 2800, False), gap("20261223", 0, True), gap("20261225", 0, True)]
        self.assertEqual(classify(missing, {"20261223"}, after),
                         (["20261222"], ["20261223"], ["20261225"]))

    def test_요청은_됐지만_일부만_들어오면_실패(self):
        self.assertEqual(classify(["20261222"], set(), [gap("20261222", 1000, True)]),
                         ([], ["20261222"], []))


class NoticeTest(unittest.TestCase):

    def test_휴장일만_있으면_공지를_올리지_않는다(self):
        self.assertEqual(notices_to_post([], [], set(), announce=False), [])

    def test_같은_제목이_있으면_다시_올리지_않는다(self):
        first = notices_to_post(["20261222"], ["20261223"], set(), announce=True)
        self.assertEqual([t for t, _ in first], [START_TITLE, "[자동 점검] 12/22 시세 재수집 완료",
                                                 "[자동 점검] 시세 수집 지연 안내 (12/23)"])
        self.assertEqual(notices_to_post(["20261222"], ["20261223"], {t for t, _ in first}, announce=True), [])

    def test_날짜가_많아도_제목은_100자를_넘지_않는다(self):
        days = [f"202612{d:02d}" for d in range(1, 23)]
        self.assertEqual(days_label(days), "12/01, 12/02, 12/03 외 19일")
        self.assertTrue(all(len(t) <= 100 for t, _ in notices_to_post(days, days, set(), announce=False)))


if __name__ == "__main__":
    unittest.main()
