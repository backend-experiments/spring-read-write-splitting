#!/usr/bin/env bash
# 부하 1회차를 실행한다: DB 기동 → 복제 대기 → 앱 기동 → 부하 · CPU 수집 → 결과 저장 → 앱 종료 · 컨테이너 삭제
# 사용: scripts/run-round.sh [--concurrency 32] [--duration 30] [--read-ratio 0.8] [--scan-rows 20000] [--read-split-first] [--out runs/<시각>]
set -euo pipefail
cd "$(dirname "$0")/.."

CONCURRENCY=32 DURATION=30 READ_RATIO=0.8 SCAN_ROWS=20000 READ_SPLIT_FIRST=false PORT=${PORT:-18080}
OUT="runs/$(date +%Y%m%d-%H%M%S)"
while [ $# -gt 0 ]; do
  case "$1" in
    --concurrency) CONCURRENCY=$2; shift 2 ;;
    --duration) DURATION=$2; shift 2 ;;
    --read-ratio) READ_RATIO=$2; shift 2 ;;
    --scan-rows) SCAN_ROWS=$2; shift 2 ;;
    --read-split-first) READ_SPLIT_FIRST=true; shift ;;
    --out) OUT=$2; shift 2 ;;
    *) echo "알 수 없는 옵션: $1" >&2; exit 2 ;;
  esac
done

# Rancher Desktop 은 소켓 경로가 기본값과 다르다
if [ -z "${DOCKER_HOST:-}" ] && [ -S "$HOME/.rd/docker.sock" ]; then export DOCKER_HOST="unix://$HOME/.rd/docker.sock"; fi
docker info >/dev/null 2>&1 || { echo "Docker 에 연결하지 못했습니다. Rancher Desktop 이나 Docker Desktop 을 실행합니다." >&2; exit 1; }

API="http://127.0.0.1:$PORT"
WORK=$(mktemp -d)
APP_PID=""
mkdir -p "$OUT"

cleanup() {
  local code=$?
  trap - EXIT INT TERM
  if [ -n "$APP_PID" ]; then kill "$APP_PID" 2>/dev/null || true; wait "$APP_PID" 2>/dev/null || true; fi
  if [ $code -ne 0 ] && [ -s "$WORK/app.log" ]; then echo "[실패] 종료 코드 $code. 앱 로그의 마지막 부분:" >&2; tail -20 "$WORK/app.log" >&2; fi
  docker compose down -v >/dev/null 2>&1 || true
  rm -rf "$WORK"
  exit $code
}
trap cleanup EXIT INT TERM

wait_until() {  # 설명 · 제한 시간(초) · 확인 명령
  local what=$1 limit=$2; shift 2
  for _ in $(seq 1 "$limit"); do "$@" >/dev/null 2>&1 && return 0; sleep 1; done
  echo "[실패] $what: ${limit}초 안에 준비되지 않았습니다." >&2; return 1
}
server_ready() { docker logs "$1" 2>&1 | grep 'ready for connections' | grep -q 'port: 3306 '; }
replica_ready() { curl -sf -m 5 "$API/api/check" | grep -q '"replicaReady":true'; }

echo "[1/5] DB 기동"
docker compose down -v >/dev/null 2>&1 || true
docker compose up -d >/dev/null 2>&1
wait_until "소스 기동" 240 server_ready read-split-source
wait_until "레플리카 기동" 240 server_ready read-split-replica

echo "[2/5] 앱 기동"
./gradlew -q bootJar 2>/dev/null
# Gradle 툴체인과 같은 Java 로 실행한다
JAVA_BIN=java
if [ -x /usr/libexec/java_home ]; then JAVA_BIN="$(/usr/libexec/java_home -v 25)/bin/java"; fi
JAR=$(ls -t build/libs/*.jar | grep -v plain | head -1)
"$JAVA_BIN" -jar "$JAR" --server.port="$PORT" >"$WORK/app.log" 2>&1 &
APP_PID=$!
wait_until "앱 기동과 초기 데이터 복제" 240 replica_ready

echo "[3/5] 부하 실행: 작업자 $CONCURRENCY · 구성마다 ${DURATION}초 · 조회 비율 $READ_RATIO · 최근 ${SCAN_ROWS}건 집계 · 읽기 분리 먼저 $READ_SPLIT_FIRST"
BODY=$(printf '{"mode":"BOTH","concurrency":%s,"durationSec":%s,"readRatio":%s,"scanRows":%s,"readSplitFirst":%s}' "$CONCURRENCY" "$DURATION" "$READ_RATIO" "$SCAN_ROWS" "$READ_SPLIT_FIRST")
curl -sf -X POST "$API/api/runs" -H 'Content-Type: application/json' -d "$BODY" >/dev/null
printf '구성\t소스 CPU(%%)\t레플리카 CPU(%%)\n' >"$OUT/cpu.tsv"
poll_progress() {
  for _ in 1 2 3; do curl -sf -m 5 "$API/api/progress" && return 0; sleep 1; done
  return 1
}
stage_of() { echo "$1" | sed -n 's/.*"stage":"\([^"]*\)".*/\1/p'; }
while :; do
  PROGRESS=$(poll_progress) || { echo "[실패] 진행 상황을 3회 연속 조회하지 못했습니다." >&2; exit 1; }
  echo "$PROGRESS" | grep -q '"running":true' || break
  STAGE=$(stage_of "$PROGRESS")
  if [ "$STAGE" = "단일 DB" ] || [ "$STAGE" = "읽기 분리" ]; then
    STATS=$(docker stats --no-stream --format '{{.Name}} {{.CPUPerc}}' read-split-source read-split-replica | tr -d '%')
    # docker stats 는 약 2초 걸린다. 그동안 측정이 끝나거나 구성이 바뀌었으면 값을 기록하지 않는다
    AFTER=$(poll_progress) || continue
    [ "$(stage_of "$AFTER")" = "$STAGE" ] || continue
    printf '%s\t%s\t%s\n' "$STAGE" "$(echo "$STATS" | awk '$1=="read-split-source"{print $2}')" "$(echo "$STATS" | awk '$1=="read-split-replica"{print $2}')" >>"$OUT/cpu.tsv"
  else
    sleep 0.5
  fi
done
echo "$PROGRESS" | grep -q '"error":null' || { echo "[실패] 부하 실행: $PROGRESS" >&2; exit 1; }

echo "[4/5] 결과 저장"
CPU_JSON=$(python3 - "$OUT/cpu.tsv" <<'PY'
import json, sys
acc = {}
for line in open(sys.argv[1], encoding="utf-8").read().splitlines()[1:]:
    name, src, rep = line.split("\t")
    a = acc.setdefault(name, [0.0, 0.0, 0])
    a[0] += float(src); a[1] += float(rep); a[2] += 1
print(json.dumps({k: {"source": round(v[0] / v[2], 1), "replica": round(v[1] / v[2], 1), "samples": v[2]} for k, v in acc.items()}))
PY
)
curl -sf -X POST "$API/api/runs/1/cpu" -H 'Content-Type: application/json' -d "$CPU_JSON" >/dev/null
curl -sf "$API/api/runs" | python3 -c 'import json,sys; print(json.dumps(json.load(sys.stdin)[0], ensure_ascii=False, indent=2))' >"$OUT/result.json"
curl -sf "$API/report.html?id=1" -o "$OUT/report.html"
{ docker logs read-split-source 2>&1 | grep -oE 'mysqld [0-9.]+' | tail -1; grep -oE 'using Java [0-9.]+|Hibernate ORM core version [0-9A-Za-z.]+' "$WORK/app.log" | sort -u; docker info --format 'Docker VM {{.NCPU}} CPU'; } >"$OUT/environment.txt"

echo "[5/5] 완료: $OUT"
