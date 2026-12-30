package experiment.readsplit

import static experiment.readsplit.load.LoadParams.Mode.BOTH

import java.sql.DriverManager
import java.sql.SQLException
import experiment.readsplit.datasource.DatabaseProperties
import experiment.readsplit.load.LoadParams
import experiment.readsplit.load.LoadRunner
import experiment.readsplit.load.ServerProbe
import experiment.readsplit.order.SingleDbOrderOperations
import experiment.readsplit.order.ReadSplitOrderOperations
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.utility.MountableFile
import spock.lang.Specification

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(WithoutLazyProxyConfiguration)
class ReadRoutingIntegrationSpec extends Specification {

  static final int SOURCE_ID = 1
  static final int REPLICA_ID = 2
  static final LoadParams SHORT_LOAD = new LoadParams(BOTH, 4, 3, 0.8, 1000, false)

  static final String[] HISTORY = ["--performance-schema-consumer-events-statements-history-long=ON",
                                   "--performance-schema-events-statements-history-long-size=50000",
                                   "--performance-schema-max-sql-text-length=256"]

  static final MySQLContainer SOURCE = mysql("--server-id=$SOURCE_ID")
  static final MySQLContainer REPLICA = mysql("--server-id=$REPLICA_ID", "--read-only=ON")

  static MySQLContainer mysql(String... command) {
    def container = new MySQLContainer("mysql:8.4.13")
        .withUsername("root").withPassword("root")
        .withCommand((command.toList() + HISTORY.toList()) as String[])
        .withCopyFileToContainer(MountableFile.forHostPath("docker/source.sql"), "/docker-entrypoint-initdb.d/01-source.sql")
    container.start()
    container
  }

  @DynamicPropertySource
  static void db(DynamicPropertyRegistry registry) {
    registry.add("experiment.db.source.host", SOURCE::getHost)
    registry.add("experiment.db.source.port", { SOURCE.getMappedPort(3306) })
    registry.add("experiment.db.replica.host", REPLICA::getHost)
    registry.add("experiment.db.replica.port", { REPLICA.getMappedPort(3306) })
  }

  @Autowired SingleDbOrderOperations singleDb
  @Autowired ReadSplitOrderOperations readSplit
  @Autowired WithoutLazyProxyConfiguration.WithoutLazyProxyOrderOperations withoutLazy
  @Autowired ServerProbe probe
  @Autowired DatabaseProperties db
  @Autowired LoadRunner runner

  def cleanupSpec() {
    [SOURCE, REPLICA]*.stop()
  }

  def "단일 DB 구성에서는 읽기 전용 트랜잭션도 소스에서 조회한다"() {
    given:
    def before = snapshot("single_db")

    when:
    def answered = singleDb.aggregateRecent(1000)

    then: "앱에서 확인한 서버가 소스다"
    answered.serverId() == SOURCE_ID

    and: "서버에서 집계한 쿼리도 소스에만 있다"
    def arrived = delta("single_db", before)
    arrived.source.selects() == 1
    arrived.replica.selects() == 0
  }

  def "읽기 분리 구성에서 읽기 전용 트랜잭션은 레플리카에서 조회한다"() {
    given:
    def before = snapshot("read_split")

    when:
    def answered = readSplit.aggregateRecent(1000)

    then:
    answered.serverId() == REPLICA_ID

    and:
    def arrived = delta("read_split", before)
    arrived.replica.selects() == 1
    arrived.source.selects() == 0
  }

  def "읽기 분리 구성에서도 쓰기 트랜잭션은 소스에 저장한다"() {
    given:
    def before = snapshot("read_split")

    when:
    def written = readSplit.place()

    then:
    written.serverId() == SOURCE_ID

    and:
    def arrived = delta("read_split", before)
    arrived.source.inserts() == 1
    arrived.replica.inserts() == 0
  }

  def "라우팅 데이터소스를 지연 커넥션 프록시로 감싸지 않으면 읽기 전용 트랜잭션도 소스에서 조회한다"() {
    given:
    def before = snapshot("read_split")

    when:
    def answered = withoutLazy.aggregateRecent(1000)

    then: "JpaTransactionManager 가 읽기 전용 속성을 등록하기 전에 커넥션을 획득한다"
    answered.serverId() == SOURCE_ID

    and: "오류 없이 소스가 응답하므로 결과값만 확인하는 테스트로는 검출할 수 없다"
    def arrived = delta("read_split", before)
    arrived.source.selects() == 1
    arrived.replica.selects() == 0
  }

  def "레플리카에 직접 쓰면 읽기 전용 오류가 발생한다"() {
    when:
    DriverManager.getConnection(db.replica().jdbcUrl("read_split"), db.username(), db.password()).withCloseable { c ->
      c.createStatement().executeUpdate("INSERT INTO orders (ordered_at, amount) VALUES (NOW(3), 1)")
    }

    then: "쓰기는 잘못 라우팅되면 실패하지만 조회는 어느 서버에서도 성공한다. 그래서 조회는 도착한 서버를 확인한다"
    def e = thrown(SQLException)
    e.message.contains("read-only")
  }

  def "단일 DB 구성에서는 부하 중 조회가 모두 소스에 도착한다"() {
    when:
    def result = runner.runConfiguration("단일 DB", singleDb, "single_db", SHORT_LOAD, 0)

    then:
    result.errors() == 0
    result.reads() > 0
    result.replica().selects() == 0
  }

  def "읽기 분리 구성에서는 부하 중 조회가 모두 레플리카에 도착한다"() {
    when:
    def result = runner.runConfiguration("읽기 분리", readSplit, "read_split", SHORT_LOAD, 0)

    then:
    result.errors() == 0
    result.source().selects() == 0
    result.replica().selects() == result.reads()
  }

  def "부하 중 앱에서 확인한 조회 서버와 서버에서 집계한 쿼리 수가 일치한다"() {
    when:
    def result = runner.runConfiguration("읽기 분리", readSplit, "read_split", SHORT_LOAD, 0)

    then: "두 값을 비교해 집계 방법의 오류를 검출한다"
    result.appReadsOnReplica() == result.replica().selects()
    result.appReadsOnSource() == result.source().selects()
  }

  private Map<String, ServerProbe.Counts> snapshot(String schema) {
    [source: probe.counts(db.source(), schema), replica: probe.counts(db.replica(), schema)]
  }

  private Map<String, ServerProbe.Counts> delta(String schema, Map<String, ServerProbe.Counts> before) {
    def now = snapshot(schema)
    [source: now.source.minus(before.source), replica: now.replica.minus(before.replica)]
  }
}
