package experiment.readsplit.order;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SingleDbOrderOperations extends OrderOperations {
  @PersistenceContext(unitName = "single-db") private EntityManager em;

  @Override protected EntityManager em() { return em; }

  @Override @Transactional(transactionManager = "singleDbTx", readOnly = true)
  public ReadResult aggregateRecent(int rows) { return doAggregate(rows); }

  @Override @Transactional(transactionManager = "singleDbTx")
  public WriteResult place() { return doPlace(); }

  @Override @Transactional(transactionManager = "singleDbTx", readOnly = true)
  public int readOnlyServerId() { return serverId(); }
}
