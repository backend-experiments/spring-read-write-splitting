#!/usr/bin/env bash
# 테스트를 두 번 실행한다: 현재 코드, 그리고 읽기 분리 구성에서 지연 커넥션 프록시를 제거한 사본
# 사본에서는 테스트가 실패해야 설정 오류를 검출한다고 판단한다. 사용: scripts/run-tests.sh [저장 위치, 기본값 reports/tests]
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=$(mkdir -p "${1:-reports/tests}" && cd "${1:-reports/tests}" && pwd)
COPY=$(mktemp -d)
trap 'rm -rf "$COPY"' EXIT

run() {  # 코드 위치 · 결과 파일
  (cd "$1" && ./gradlew test --rerun --console=plain 2>&1 || true) | grep -E ' (PASSED|FAILED)$|^[0-9]+ tests completed|^BUILD' >"$2" || true
  printf '통과 %s건, 실패 %s건\n' "$(grep -c ' PASSED$' "$2" || true)" "$(grep -c '^[A-Za-z].* FAILED$' "$2" || true)" | tee -a "$2"
}

echo "현재 코드"
run . "$OUT/current.txt"

cp -R build.gradle settings.gradle gradlew gradle docker src "$COPY/"
CONFIG="$COPY/src/main/java/experiment/readsplit/datasource/DataSourceConfigurations.java"
sed -i.bak 's/return new LazyConnectionDataSourceProxy(routing(p, "read_split"));/return routing(p, "read_split");/' "$CONFIG"
if cmp -s "$CONFIG" "$CONFIG.bak"; then echo "[실패] 지연 커넥션 프록시를 제거하지 못했습니다." >&2; exit 1; fi
rm "$CONFIG.bak"
echo "지연 커넥션 프록시를 제거한 사본"
run "$COPY" "$OUT/without-lazy-proxy.txt"
