package experiment.readsplit.datasource

import static experiment.readsplit.datasource.ReplicaRoutingDataSource.Node.REPLICA
import static experiment.readsplit.datasource.ReplicaRoutingDataSource.Node.SOURCE

import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.Specification

class ReplicaRoutingDataSourceSpec extends Specification {

  def sut = new ReplicaRoutingDataSource()

  def cleanup() {
    TransactionSynchronizationManager.setCurrentTransactionReadOnly(false)
  }

  def "읽기 전용 트랜잭션이면 레플리카를 선택한다"() {
    given:
    TransactionSynchronizationManager.setCurrentTransactionReadOnly(true)

    expect: "선택 규칙만 확인한다. 규칙이 호출되는 시점은 통합 테스트에서 확인한다"
    sut.determineCurrentLookupKey() == REPLICA
  }

  def "읽기 전용 트랜잭션이 아니면 소스를 선택한다"() {
    expect:
    sut.determineCurrentLookupKey() == SOURCE
  }
}
