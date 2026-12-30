package experiment.readsplit.order;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReadSplitOrderOperations extends OrderOperations {
  @PersistenceContext(unitName = "read-split") private EntityManager em;

  @Override protected EntityManager em() { return em; }

  @Override @Transactional(transactionManager = "readSplitTx", readOnly = true)
  public ReadResult aggregateRecent(int rows) { return doAggregate(rows); }

  @Override @Transactional(transactionManager = "readSplitTx")
  public WriteResult place() { return doPlace(); }

  @Override @Transactional(transactionManager = "readSplitTx", readOnly = true)
  public int readOnlyServerId() { return serverId(); }

  @Transactional(transactionManager = "readSplitTx", readOnly = true)
  public boolean existsInReadOnlyTx(long id) { return doExists(id); }

  @Transactional(transactionManager = "readSplitTx")
  public boolean existsInWriteTx(long id) { return doExists(id); }
}
