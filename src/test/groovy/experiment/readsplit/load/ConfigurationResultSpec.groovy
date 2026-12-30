package experiment.readsplit.load

import experiment.readsplit.load.ServerProbe.Counts
import experiment.readsplit.load.ServerProbe.StatementHistory
import experiment.readsplit.load.ConfigurationResult.Latency
import spock.lang.Specification

class ConfigurationResultSpec extends Specification {

  static final Latency NONE = Latency.NONE

  static ConfigurationResult arrived(long sourceSelects, long replicaSelects, long replicaInserts) {
    new ConfigurationResult("sut", 1000, 10, 2, 0, null, 12, NONE, NONE, 0, 0,
        new Counts(sourceSelects, 2), new Counts(replicaSelects, replicaInserts),
        new StatementHistory(1, 10), new StatementHistory(1, 10), 0, [])
  }

  def "조회가 소스에 #sourceSelects 건, 레플리카에 #replicaSelects 건 도착하면 레플리카 비율은 #share 이다"() {
    expect:
    arrived(sourceSelects, replicaSelects, 0).replicaShareOfReads() == share

    where:
    sourceSelects | replicaSelects || share
    10            | 0              || 0.0
    0             | 10             || 1.0
    3             | 7              || 0.7
  }

  def "조회가 모두 소스에 도착하면 판정에 소스를 적는다"() {
    expect:
    arrived(10, 0, 0).verdict().contains("모두 소스에")
  }

  def "조회만 모두 레플리카에 도착하면 조회와 쓰기의 도착 서버를 각각 적는다"() {
    expect:
    arrived(0, 10, 0).verdict().contains("조회는 레플리카에, 쓰기는 소스에")
  }

  def "조회 일부만 레플리카에 도착하면 레플리카 비율을 판정에 적는다"() {
    expect:
    arrived(3, 7, 0).verdict().contains("70.0%")
  }
}
