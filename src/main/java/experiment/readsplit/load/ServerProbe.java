package experiment.readsplit.load;

import experiment.readsplit.datasource.DatabaseProperties;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.stereotype.Component;

@Component
public class ServerProbe {

  static final long INITIAL_ROWS = 200_000;

  private final DatabaseProperties p;

  public ServerProbe(DatabaseProperties p) { this.p = p; }

  // why: 복제가 ROW 형식이라 레플리카가 적용한 변경은 문장 이력에 SELECT · INSERT 문으로 남지 않는다. 레플리카의 SELECT 는 앱이 보낸 것이다
  public Counts counts(DatabaseProperties.Node node, String schema) {
    statementHistory(node).requireNotFull(node);
    String sql = """
        SELECT COALESCE(SUM(UPPER(SQL_TEXT) LIKE 'SELECT%ORDERS%'), 0),
               COALESCE(SUM(UPPER(SQL_TEXT) LIKE 'INSERT%ORDERS%'), 0)
        FROM performance_schema.events_statements_history_long
        WHERE CURRENT_SCHEMA = ?""";
    try (Connection c = admin(node); var ps = c.prepareStatement(sql)) {
      ps.setString(1, schema);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return new Counts(rs.getLong(1), rs.getLong(2));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("문장 이력 조회 실패: " + node, e);
    }
  }

  // why: 이력은 서버 전체가 공유한다. 스키마로 거른 건수로는 가득 찬 것을 알 수 없어 전체 행 수를 상한과 비교한다
  public StatementHistory statementHistory(DatabaseProperties.Node node) {
    String sql = "SELECT COUNT(*), @@performance_schema_events_statements_history_long_size FROM performance_schema.events_statements_history_long";
    try (Connection c = admin(node); var st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
      rs.next();
      return new StatementHistory(rs.getLong(1), rs.getLong(2));
    } catch (SQLException e) {
      throw new IllegalStateException("문장 이력 조회 실패: " + node, e);
    }
  }

  public void resetHistory(DatabaseProperties.Node node) {
    try (Connection c = admin(node); var st = c.createStatement()) {
      st.execute("TRUNCATE TABLE performance_schema.events_statements_history_long");
    } catch (SQLException e) {
      throw new IllegalStateException("문장 이력 초기화 실패: " + node, e);
    }
  }

  public boolean initialDataReplicated() {
    String sql = "SELECT (SELECT COUNT(*) FROM single_db.orders), (SELECT COUNT(*) FROM read_split.orders)";
    try (Connection c = admin(p.replica()); var st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1) >= INITIAL_ROWS && rs.getLong(2) >= INITIAL_ROWS;
    } catch (SQLException e) {
      return false;
    }
  }

  public long replicaLagSeconds() {
    try (Connection c = admin(p.replica()); var st = c.createStatement(); ResultSet rs = st.executeQuery("SHOW REPLICA STATUS")) {
      if (!rs.next()) return -1;
      long v = rs.getLong("Seconds_Behind_Source");
      return rs.wasNull() ? -1 : v;
    } catch (SQLException e) {
      return -1;
    }
  }

  private Connection admin(DatabaseProperties.Node node) throws SQLException {
    return DriverManager.getConnection(node.jdbcUrl("performance_schema"), p.adminUsername(), p.adminPassword());
  }

  public record Counts(long selects, long inserts) {
    public Counts minus(Counts o) { return new Counts(selects - o.selects, inserts - o.inserts); }
  }

  public record StatementHistory(long recorded, long capacity) {
    public void requireNotFull(DatabaseProperties.Node node) {
      if (recorded >= capacity) {
        throw new IllegalStateException("문장 이력이 가득 차 집계할 수 없습니다(%s, 상한 %,d건). 실행 시간이나 작업자 수를 줄입니다.".formatted(node, capacity));
      }
    }
  }
}
