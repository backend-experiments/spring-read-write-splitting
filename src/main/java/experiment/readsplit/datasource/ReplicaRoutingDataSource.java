package experiment.readsplit.datasource;

import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public class ReplicaRoutingDataSource extends AbstractRoutingDataSource {

  public enum Node { SOURCE, REPLICA }

  // why: 서버는 커넥션을 획득할 때 한 번 선택된다. 읽기 전용 속성이 등록되기 전에 호출되면 소스를 선택한다
  @Override
  protected Object determineCurrentLookupKey() {
    return TransactionSynchronizationManager.isCurrentTransactionReadOnly() ? Node.REPLICA : Node.SOURCE;
  }
}
