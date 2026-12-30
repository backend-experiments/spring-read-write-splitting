package experiment.readsplit

import java.sql.DriverManager
import experiment.readsplit.order.ReadSplitOrderOperations
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.containers.Network
import org.testcontainers.utility.MountableFile
import spock.lang.Specification

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ReplicationLagSpec extends Specification {

  static final int SOURCE_ID = 1
  static final int DELAY_SEC = 2
  static final Network NETWORK = Network.newNetwork()

  static final MySQLContainer SOURCE = start(new MySQLContainer("mysql:8.4.13")
      .withNetworkAliases("source")
      .withCommand("--server-id=1", "--log-bin=mysql-bin", "--gtid-mode=ON", "--enforce-gtid-consistency=ON")
      .withCopyFileToContainer(MountableFile.forHostPath("docker/source.sql"), "/docker-entrypoint-initdb.d/01-source.sql"))
  static final MySQLContainer REPLICA = start(new MySQLContainer("mysql:8.4.13")
      .withCommand("--server-id=2", "--relay-log=relay-bin", "--gtid-mode=ON", "--enforce-gtid-consistency=ON", "--read-only=ON"))
  static final boolean REPLICATING = replicate()

  static MySQLContainer start(MySQLContainer container) {
    container.withNetwork(NETWORK).withUsername("root").withPassword("root").start()
    container
  }

  static boolean replicate() {
    onReplica("""CHANGE REPLICATION SOURCE TO SOURCE_HOST='source', SOURCE_PORT=3306, SOURCE_USER='repl', SOURCE_PASSWORD='repl',
        SOURCE_AUTO_POSITION=1, GET_SOURCE_PUBLIC_KEY=1""", "START REPLICA")
    long deadline = System.currentTimeMillis() + 120_000
    while (System.currentTimeMillis() < deadline) {
      if (replicaRows() == 200_000) return true
      sleep(500)
    }
    throw new IllegalStateException("레플리카가 초기 데이터를 모두 복제하지 못했다")
  }

  static long replicaRows() {
    try {
      DriverManager.getConnection(REPLICA.jdbcUrl, "root", "root").withCloseable { c ->
        def rs = c.createStatement().executeQuery("SELECT COUNT(*) FROM read_split.orders")
        rs.next()
        rs.getLong(1)
      }
    } catch (Exception ignored) {
      -1
    }
  }

  static void onReplica(String... statements) {
    DriverManager.getConnection(REPLICA.jdbcUrl, "root", "root").withCloseable { c ->
      statements.each { c.createStatement().execute(it) }
    }
  }

  static void delayReplica(int seconds) {
    onReplica("STOP REPLICA SQL_THREAD", "CHANGE REPLICATION SOURCE TO SOURCE_DELAY=$seconds", "START REPLICA SQL_THREAD")
  }

  @DynamicPropertySource
  static void db(DynamicPropertyRegistry registry) {
    registry.add("experiment.db.source.host", SOURCE::getHost)
    registry.add("experiment.db.source.port", { SOURCE.getMappedPort(3306) })
    registry.add("experiment.db.replica.host", REPLICA::getHost)
    registry.add("experiment.db.replica.port", { REPLICA.getMappedPort(3306) })
  }

  @Autowired ReadSplitOrderOperations readSplit

  def setup() {
    delayReplica(DELAY_SEC)
  }

  def cleanup() {
    delayReplica(0)
  }

  def cleanupSpec() {
    [REPLICA, SOURCE]*.stop()
    NETWORK.close()
  }

  def "복제가 지연되면 방금 저장한 행이 읽기 전용 트랜잭션에서 조회되지 않는다"() {
    when:
    def written = readSplit.place()

    then: "쓰기는 소스에 도착했다"
    written.serverId() == SOURCE_ID

    and: "읽기 전용 트랜잭션은 레플리카에서 조회하고 레플리카에는 아직 그 행이 없다"
    !readSplit.existsInReadOnlyTx(written.id())
  }

  def "readOnly 를 지정하지 않은 트랜잭션에서는 방금 저장한 행이 바로 조회된다"() {
    when:
    def written = readSplit.place()

    then:
    readSplit.existsInWriteTx(written.id())
  }

  def "지연 시간이 지나면 읽기 전용 트랜잭션에서도 저장한 행이 조회된다"() {
    given:
    def written = readSplit.place()

    when:
    long deadline = System.currentTimeMillis() + (DELAY_SEC + 10) * 1000L
    boolean visible = false
    while (!visible && System.currentTimeMillis() < deadline) {
      visible = readSplit.existsInReadOnlyTx(written.id())
      if (!visible) sleep(200)
    }

    then: "레플리카에 변경이 적용된 뒤에는 조회된다"
    visible
  }
}
