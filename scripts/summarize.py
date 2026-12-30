"""회차별 result.json 을 표로 합치고 docs/method.md 의 판정 기준과 대조한다. 사용: python3 scripts/summarize.py reports"""
import csv, json, pathlib, statistics, sys

out = pathlib.Path(sys.argv[1])
rows, pairs = [], []
for path in sorted(out.glob("round-*/result.json")):
    run = json.loads(path.read_text(encoding="utf-8"))
    number = int(path.parent.name.split("-")[1])
    result = {r["configuration"]: r for r in run["results"]}
    pairs.append((number, result["단일 DB"], result["읽기 분리"]))
    for position, r in enumerate(run["results"], 1):
        cpu = run["cpu"][r["configuration"]]
        rows.append({
            "회차": number, "실행 순서": position, "구성": r["configuration"],
            "소스 도착 조회": r["source"]["selects"], "레플리카 도착 조회": r["replica"]["selects"],
            "소스 도착 쓰기": r["source"]["inserts"], "레플리카 도착 쓰기": r["replica"]["inserts"],
            "앱 확인 소스 조회": r["appReadsOnSource"], "앱 확인 레플리카 조회": r["appReadsOnReplica"], "앱 쓰기": r["writes"],
            "오류": r["errors"], "처리량(ops/s)": r["opsPerSec"],
            "조회 p50(ms)": r["readLatency"]["p50"], "조회 p99(ms)": r["readLatency"]["p99"],
            "쓰기 p50(ms)": r["writeLatency"]["p50"], "쓰기 p99(ms)": r["writeLatency"]["p99"],
            "소스 CPU(%)": cpu["source"], "레플리카 CPU(%)": cpu["replica"], "최대 복제 지연(초)": r["maxLagSec"],
            "소스 문장 이력": r["sourceHistory"]["recorded"], "레플리카 문장 이력": r["replicaHistory"]["recorded"], "문장 이력 상한": r["sourceHistory"]["capacity"],
        })
with open(out / "summary.csv", "w", newline="", encoding="utf-8") as f:
    writer = csv.DictWriter(f, rows[0].keys(), lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)

def arrived(single, split):
    clean = all(r["errors"] == 0 and r["replica"]["inserts"] == 0 for r in (single, split))
    return (clean and single["source"]["selects"] > 0 and single["replica"]["selects"] == 0
            and split["replica"]["selects"] > 0 and split["source"]["selects"] == 0)

def consistent(r):
    return (r["source"]["selects"] == r["appReadsOnSource"] and r["replica"]["selects"] == r["appReadsOnReplica"]
            and r["source"]["inserts"] == r["writes"])

p99 = [split["writeLatency"]["p99"] / single["writeLatency"]["p99"] for _, single, split in pairs]
ops = [split["opsPerSec"] / single["opsPerSec"] for _, single, split in pairs]
n = len(pairs)
lines = [
    f"측정한 회차: {n}",
    f"집계 일치 (서버에서 집계한 값 = 앱에서 확인한 값): {sum(consistent(s) and consistent(r) for _, s, r in pairs)}/{n}회차",
    f"도착 서버 성공 기준: {sum(arrived(s, r) for _, s, r in pairs)}/{n}회차 충족",
    f"쓰기 지연 p99 비율 (읽기 분리 / 단일 DB): {', '.join(f'{v:.3f}' for v in p99)}",
    f"  예측 (모든 회차 0.5 이하): {'유지' if max(p99) <= 0.5 else '기각'}",
    f"처리량 비율 (읽기 분리 / 단일 DB): {', '.join(f'{v:.3f}' for v in ops)}, 중앙값 {statistics.median(ops):.3f}",
    f"  예측 (중앙값 0.9 ~ 1.1): {'유지' if 0.9 <= statistics.median(ops) <= 1.1 else '기각'}",
]
(out / "summary.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
print("\n".join(lines))
