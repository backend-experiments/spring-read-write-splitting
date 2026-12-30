package experiment.readsplit.order;

import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.concurrent.ThreadLocalRandom;

public abstract class OrderOperations {

  public static final int SOURCE_ID = 1;

  protected abstract EntityManager em();

  public abstract ReadResult aggregateRecent(int rows);

  public abstract WriteResult place();

  public abstract int readOnlyServerId();

  protected ReadResult doAggregate(int rows) {
    int serverId = serverId();
    Object[] row = (Object[]) em().createNativeQuery(
            "SELECT COUNT(*), COALESCE(SUM(amount), 0) FROM (SELECT amount FROM orders ORDER BY id DESC LIMIT ?) recent")
        .setParameter(1, rows)
        .getSingleResult();
    return new ReadResult(serverId, ((Number) row[0]).longValue(), ((Number) row[1]).longValue());
  }

  protected WriteResult doPlace() {
    var order = new OrderRecord(LocalDateTime.now(), ThreadLocalRandom.current().nextInt(1000, 100_000));
    em().persist(order);
    em().flush();
    return new WriteResult(serverId(), order.id());
  }

  protected boolean doExists(long id) {
    return ((Number) em().createNativeQuery("SELECT COUNT(*) FROM orders WHERE id = ?")
        .setParameter(1, id).getSingleResult()).longValue() > 0;
  }

  protected int serverId() {
    return ((Number) em().createNativeQuery("SELECT @@server_id").getSingleResult()).intValue();
  }

  public record ReadResult(int serverId, long rows, long sum) {}

  public record WriteResult(int serverId, long id) {}
}
