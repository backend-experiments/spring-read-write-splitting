# 실험 구성 설계

이 문서는 실험이 어떤 구성 요소로 이루어지고, 라우팅 데이터소스가 언제 서버를 선택하는지 답합니다. 비교 조건과 판정 기준은 [method.md](method.md), 결과는 [results.md](results.md) 에 있습니다.

## 시스템 컨텍스트 다이어그램

실험 앱이 누구와 무엇을 주고받는지 보여 줍니다. 앱 내부는 생략했습니다.

```mermaid
flowchart LR
  U(["실험 실행자"])
  A["실험 앱<br/>부하를 발생시키고<br/>쿼리가 도착한 서버를 집계"]
  D[("MySQL 복제 구성<br/>소스 1대 · 레플리카 1대")]
  U -->|"부하 조건 지정, 실행"| A
  A -->|"조회 · 쓰기, 문장 이력 조회 (JDBC)"| D
  A -->|"비교 보고서 (HTML)"| U
```

## 컨테이너 다이어그램

따로 실행되는 단위와 그 사이의 통신을 보여 줍니다. 읽기 분리 구성의 경로이고, 단일 DB 구성은 조회와 쓰기를 모두 소스로 보냅니다.

```mermaid
flowchart LR
  R["실행 스크립트<br/>scripts/run-round.sh"]
  A["실험 앱<br/>Spring Boot · JPA"]
  S[("소스<br/>MySQL · CPU 0번")]
  P[("레플리카<br/>MySQL · CPU 1번 · read_only")]
  R -->|"부하 실행, CPU 측정값 등록 (HTTP)"| A
  A -->|"쓰기 (JDBC)"| S
  A -->|"조회 (JDBC)"| P
  S -->|"비동기 복제 (GTID · ROW)"| P
```

스크립트는 `docker stats` 로 두 서버의 CPU 사용률도 수집합니다.

## 읽기 분리의 구성 요소

읽기 분리는 다음 세 가지로 구성합니다.

| 구성 요소 | 하는 일 | 코드 |
|---|---|---|
| 라우팅 데이터소스 | 소스 · 레플리카의 커넥션 풀을 각각 만들고, 현재 트랜잭션이 읽기 전용이면 레플리카를 선택합니다. | `ReplicaRoutingDataSource` · `DataSourceConfigurations.routing` |
| 지연 커넥션 프록시 | 라우팅 데이터소스를 감싸서 JPA(EntityManagerFactory)에 연결합니다. 실제 커넥션 획득을 첫 쿼리 실행 시점으로 미룹니다. | `DataSourceConfigurations.readSplitDataSource` |
| 읽기 전용 트랜잭션 | 조회 메서드에 `readOnly = true` 를 지정합니다. | `ReadSplitOrderOperations` |

```java
@Bean
DataSource readSplitDataSource(DatabaseProperties p) {
  return new LazyConnectionDataSourceProxy(routing(p, "read_split"));
}
```

## 동적 다이어그램: 프록시가 없을 때

라우팅 데이터소스는 **커넥션을 획득할 때 한 번** 서버를 선택합니다. `JpaTransactionManager` 는 트랜잭션의 읽기 전용 속성을 `TransactionSynchronizationManager` 에 등록하기 **전에** 커넥션을 획득합니다. 그래서 읽기 전용 트랜잭션도 소스를 선택합니다.

```mermaid
sequenceDiagram
    participant S as 조회 메서드 (readOnly)
    participant TM as JpaTransactionManager
    participant R as 라우팅 데이터소스
    participant SYNC as TransactionSynchronizationManager
    S->>TM: getTransaction
    TM->>R: doBegin, 커넥션 획득
    R->>SYNC: isCurrentTransactionReadOnly()
    SYNC-->>R: false (아직 등록 전)
    R-->>TM: 소스 커넥션
    TM->>SYNC: prepareSynchronization, readOnly = true 등록
    S->>R: 쿼리를 이미 획득한 소스 커넥션으로 실행
```

## 동적 다이어그램: 프록시가 있을 때

지연 커넥션 프록시는 프록시 커넥션을 먼저 반환하고, 첫 쿼리를 실행할 때 실제 커넥션을 획득합니다. 그때는 읽기 전용 속성이 등록되어 있어 레플리카를 선택합니다.

```mermaid
sequenceDiagram
    participant S as 조회 메서드 (readOnly)
    participant TM as JpaTransactionManager
    participant L as 지연 커넥션 프록시
    participant R as 라우팅 데이터소스
    participant SYNC as TransactionSynchronizationManager
    S->>TM: getTransaction
    TM->>L: doBegin, 커넥션 획득
    L-->>TM: 프록시 커넥션
    TM->>SYNC: prepareSynchronization, readOnly = true 등록
    S->>L: 첫 쿼리 실행
    L->>R: 실제 커넥션 획득
    R->>SYNC: isCurrentTransactionReadOnly()
    SYNC-->>R: true
    R-->>L: 레플리카 커넥션
```

## 결정과 근거

값을 정한 이유는 [method.md](method.md) 「값과 이유」에 있습니다. 여기에는 구조를 정한 이유를 적습니다.

| 결정 | 이유 |
|---|---|
| 서버마다 서로 다른 CPU 코어를 1개씩 고정합니다(`cpuset`). | 두 서버가 같은 코어를 공유하면 조회를 레플리카로 보내도 그 부하가 소스의 CPU 에 영향을 줍니다. |
| 구성마다 스키마를 나눕니다. | 서버에 도착한 쿼리를 스키마 이름으로 구분해 집계합니다. |
| 회차마다 DB 와 앱을 새로 기동합니다. | 앞 회차에서 저장한 행과 캐시가 다음 회차에 남지 않습니다. |
| 회차마다 먼저 실행할 구성을 바꿉니다. | 한 순서로만 실행하면 실행 순서의 영향과 구성의 차이를 구분할 수 없습니다. |
| 도착한 쿼리를 문장 이력으로 집계합니다. | 다이제스트 요약은 여러 스레드가 같은 행을 갱신합니다. 사전 측정에서 앱에서 확인한 값보다 최대 0.3% 적게 집계된 실행이 있었습니다. |
| 문장 이력이 상한에 도달하면 측정을 실패로 처리합니다. | 상한을 넘으면 먼저 실행한 쿼리가 이력에서 삭제되어 집계가 누락됩니다. |
| 지연 측정값을 작업자마다 따로 저장하고 실행 뒤에 합칩니다. | 공유 자료구조에 기록하면 기록할 때의 경합이 지연에 포함됩니다. |

## 코드 구조

Java 경로는 `src/main/java/experiment/readsplit/` 기준입니다.

| 경로 | 역할 |
|---|---|
| `datasource/ReplicaRoutingDataSource` | 읽기 전용 여부로 소스 · 레플리카를 선택합니다. |
| `datasource/DataSourceConfigurations` | 단일 DB 구성과 읽기 분리 구성을 정의합니다. |
| `order/*OrderOperations` | 조회와 쓰기를 실행하고, 응답한 서버의 `@@server_id` 를 반환합니다. |
| `load/LoadRunner` | 부하를 실행하고 지연 · 처리량을 집계합니다. |
| `load/ServerProbe` | 서버에 도착한 쿼리 수와 복제 지연을 조회합니다. |
| `web/` · `src/main/resources/static/index.html` | 부하 실행 화면과 보고서 |
| `docker/` · `docker-compose.yml` | 소스 · 레플리카, 스키마, 초기 데이터, 계정 |
| `scripts/run-round.sh` · `scripts/run-measurement.sh` | 부하 1회차 실행, 6회차 측정 |
| `scripts/summarize.py` | 회차별 결과를 합치고 판정 기준과 대조합니다. |
| `scripts/run-tests.sh` | 현재 코드와 프록시를 제거한 사본에서 테스트를 실행합니다. |
| `src/test/groovy/experiment/readsplit/WithoutLazyProxyConfiguration` | 읽기 분리(프록시 제외) 구성. 테스트에서만 사용합니다. |
