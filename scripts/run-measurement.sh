#!/usr/bin/env bash
# 6회차를 측정한다. 홀수 회차는 단일 DB 를, 짝수 회차는 읽기 분리를 먼저 실행한다
# 사용: scripts/run-measurement.sh [저장 위치, 기본값 reports]
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=${1:-reports}
for round in 1 2 3 4 5 6; do
  echo "== ${round}회차"
  if [ $((round % 2)) -eq 0 ]; then
    scripts/run-round.sh --out "$OUT/round-$round" --read-split-first
  else
    scripts/run-round.sh --out "$OUT/round-$round"
  fi
done
python3 scripts/summarize.py "$OUT"
