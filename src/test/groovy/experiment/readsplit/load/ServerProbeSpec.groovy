package experiment.readsplit.load

import experiment.readsplit.datasource.DatabaseProperties.Node
import experiment.readsplit.load.ServerProbe.StatementHistory
import spock.lang.Specification

class ServerProbeSpec extends Specification {

  static final Node SERVER = new Node("localhost", 3306)

  def "문장 이력이 상한에 도달하면 집계하지 않고 예외가 발생한다"() {
    when:
    new StatementHistory(200, 200).requireNotFull(SERVER)

    then:
    thrown(IllegalStateException)
  }

  def "문장 이력이 상한보다 적으면 집계할 수 있다"() {
    when:
    new StatementHistory(199, 200).requireNotFull(SERVER)

    then:
    noExceptionThrown()
  }
}
