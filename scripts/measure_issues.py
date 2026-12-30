"""격리된 정산 실습 서버의 읽기 응답만 정해진 횟수로 비교한다."""
import hashlib
import json
import math
import time
from concurrent.futures import ThreadPoolExecutor
from urllib.request import build_opener, ProxyHandler, HTTPRedirectHandler


class LocalOnly(HTTPRedirectHandler):
    # 측정 중 다른 주소로 이동하거나 실패한 요청을 다시 보내지 않는다.
    def redirect_request(self, *args):
        return None


def check(path):
    """동일한 응답을 순서까지 비교한다. 실제 행은 출력하지 않는다."""
    client = build_opener(ProxyHandler({}), LocalOnly())
    start = time.perf_counter()
    with client.open("http://127.0.0.1:18160/api/" + path, timeout=2) as response:
        data = json.load(response)
        elapsed = 1000 * (time.perf_counter() - start)
        if response.status != 200 or elapsed >= 2000 or not isinstance(data, list):
            raise RuntimeError("측정 중단")
    raw = json.dumps(data, sort_keys=True).encode()
    return elapsed, len(data), hashlib.sha256(raw).hexdigest()


def measure():
    """동시 3개씩 12회만 측정하고 각 묶음 사이에 잠시 쉰다."""
    first = "issues?store=0&reason=ALL&page=0"
    sample = [check(first) for _ in range(3)]
    if sample[0][1] != 20:
        raise RuntimeError("마감 자료 확인 필요")
    times = []
    with ThreadPoolExecutor(max_workers=3) as pool:
        for _ in range(12):
            batch = list(pool.map(check, [first] * 3))
            if any(row[1:] != sample[0][1:] for row in sample + batch):
                raise RuntimeError("응답 변경")
            times.extend(row[0] for row in batch)
            time.sleep(0.25)
    times.sort()
    for p in (50, 95, 100):
        print("p%d = %.2f ms" % (p, times[math.ceil(len(times)*p/100)-1]))
    # 맨 끝, 결과 없음, 복합 필터, 전체 집계가 인덱스 적용 전후에 같은지 확인한다.
    for key in (first, "issues?page=2499", "issues?page=2500",
                "issues?store=2&day=2026-01-02&reason=NO_PAYMENT", "summary"):
        print(key, *check(key)[1:])


if __name__ == "__main__":
    measure()
