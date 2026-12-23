"""운영 점검 RPA: 시세 수집 누락을 찾아 다시 수집하고, 복구되거나 늦어지면 SYSTEM 공지를 올린다.

GitHub Actions(.github/workflows/rpa-daily-check.yml)가 월~토 12:30 KST(11:00 백필 뒤)에 실행한다.
관리자 API 만 부른다: 로그인 → GET /api/admin/collect/gaps → POST /api/stock/collect → POST /api/admin/notices.
환경변수: RPA_ADMIN_EMAIL, RPA_ADMIN_PASSWORD, API_BASE(기본 운영), ANNOUNCE(true 면 시작 안내 공지).
토큰·이메일은 출력하지 않는다.
"""
import json
import os
import sys
import urllib.error
import urllib.request

API = os.environ.get("API_BASE", "https://api.jyyouk.store")
GAP_DAYS = 30
START_TITLE = "[자동 점검] 시세 수집 자동 점검을 시작합니다"
START_BODY = ("매일(월~토) 낮 12시 30분 무렵 시세 수집 상태를 자동으로 점검합니다.\n"
              "빠진 날이 있으면 다시 수집하고, 복구했거나 수집이 늦어질 때 [자동 점검] 공지로 알려 드립니다.\n"
              "이 공지는 자동화 프로그램이 작성했습니다.")


def mmdd(bas_dt):
    return f"{bas_dt[4:6]}/{bas_dt[6:8]}"


def days_label(days):
    """제목 길이(100자)를 넘지 않게 3일까지만 적고 나머지는 '외 N일'로 줄인다."""
    labels = [mmdd(d) for d in sorted(days)]
    return ", ".join(labels) if len(labels) <= 3 else f"{', '.join(labels[:3])} 외 {len(labels) - 3}일"


def classify(missing, request_failed, after):
    """재수집 결과를 나눈다.
    missing: 재수집한 날, request_failed: 재수집 요청이 오류로 끝난 날, after: 재수집 뒤 gaps.
    반환: (복구된 날, 실패한 날, 휴장일로 보이는 날). 요청은 성공했는데 여전히 0건이면 그날은 시세가 없는 휴장일이다.
    """
    after_by_day = {g["basDt"]: g for g in after}
    recovered, failed, holiday = [], [], []
    for d in missing:
        g = after_by_day.get(d, {"missing": True, "count": 0})
        if not g["missing"]:
            recovered.append(d)
        elif d not in request_failed and g["count"] == 0:
            holiday.append(d)
        else:
            failed.append(d)
    return recovered, failed, holiday


def notices_to_post(recovered, failed, existing_titles, announce):
    """올릴 공지 (제목, 본문) 목록. 같은 제목이 이미 있으면 다시 올리지 않는다."""
    notices = []
    if announce:
        notices.append((START_TITLE, START_BODY))
    if recovered:
        notices.append((f"[자동 점검] {days_label(recovered)} 시세 재수집 완료",
                        f"자동 점검에서 {days_label(recovered)} 시세가 빠진 것을 확인해 다시 수집했습니다.\n"
                        "지금은 정상적으로 조회됩니다. 이용에 불편을 드려 죄송합니다."))
    if failed:
        notices.append((f"[자동 점검] 시세 수집 지연 안내 ({days_label(failed)})",
                        f"{days_label(failed)} 시세를 아직 가져오지 못했습니다.\n"
                        "공공데이터 제공처 사정으로 수집이 늦어지고 있으며, 확인되는 대로 다시 수집하겠습니다.\n"
                        "그동안 시세와 시그널은 이전 거래일 기준으로 보일 수 있습니다."))
    return [(t, b) for t, b in notices if t not in existing_titles]


def call(method, path, token=None, body=None, timeout=30):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=timeout) as res:
        raw = res.read().decode()
    return json.loads(raw) if raw[:1] in "[{" else raw  # /api/stock/collect 는 평문으로 답한다


def summarize(lines):
    path = os.environ.get("GITHUB_STEP_SUMMARY")
    text = "\n".join(lines)
    print(text)
    if path:
        with open(path, "a", encoding="utf-8") as f:
            f.write(text + "\n")


def main():
    try:
        token = call("POST", "/api/auth/login", body={
            "email": os.environ["RPA_ADMIN_EMAIL"], "password": os.environ["RPA_ADMIN_PASSWORD"]})["accessToken"]
    except urllib.error.HTTPError as e:
        print(f"관리자 로그인 실패: HTTP {e.code} (Secrets 의 계정 정보를 확인하십시오)")
        return 1

    gaps_path = f"/api/admin/collect/gaps?days={GAP_DAYS}"
    gaps = call("GET", gaps_path, token)
    missing = [g["basDt"] for g in gaps if g["missing"]]
    request_failed = set()
    for d in missing:
        try:
            call("POST", f"/api/stock/collect?basDt={d}", token, timeout=300)
        except urllib.error.HTTPError as e:
            request_failed.add(d)
            print(f"{d} 재수집 요청 실패: HTTP {e.code}")
    after = call("GET", gaps_path, token) if missing else gaps
    recovered, failed, holiday = classify(missing, request_failed, after)

    existing = {n["title"] for n in call("GET", "/api/notices")}
    posted = notices_to_post(recovered, failed, existing, os.environ.get("ANNOUNCE") == "true")
    for title, body in posted:
        call("POST", "/api/admin/notices", token, {"title": title, "content": body, "source": "SYSTEM"})

    lines = [f"## 시세 수집 자동 점검 (최근 {GAP_DAYS}일 평일 {len(gaps)}일)", "",
             "| 구분 | 날짜 |", "| --- | --- |"]
    for name, days in (("누락", missing), ("복구", recovered), ("실패", failed), ("휴장일로 보임", holiday)):
        lines.append(f"| {name} | {', '.join(mmdd(d) for d in days) or '-'} |")
    lines += ["", "올린 공지: " + (", ".join(t for t, _ in posted) or "없음")]
    summarize(lines)
    return 1 if failed else 0  # 실패면 워크플로를 실패로 끝내 소유자에게 메일이 가게 한다


if __name__ == "__main__":
    sys.exit(main())
