package experiment.readsplit.load

import static experiment.readsplit.load.LoadParams.Mode.BOTH

import spock.lang.Specification

class LoadParamsSpec extends Specification {

  def "#field 이(가) #value 이면 부하를 시작하기 전에 예외가 발생한다"() {
    when:
    new LoadParams(BOTH, concurrency, durationSec, readRatio, scanRows, false)

    then:
    thrown(IllegalArgumentException)

    where:
    field          | value  || concurrency | durationSec | readRatio | scanRows
    "동시 작업자"   | 0      || 0           | 15          | 0.8       | 1000
    "동시 작업자"   | 257    || 257         | 15          | 0.8       | 1000
    "실행 시간"     | 2      || 16          | 2           | 0.8       | 1000
    "실행 시간"     | 301    || 16          | 301         | 0.8       | 1000
    "조회 비율"     | -0.1   || 16          | 15          | -0.1      | 1000
    "조회 비율"     | 1.1    || 16          | 15          | 1.1       | 1000
    "집계 건수"     | 0      || 16          | 15          | 0.8       | 0
    "집계 건수"     | 200001 || 16          | 15          | 0.8       | 200001
  }

  def "기본값은 두 구성을 비교하는 설정이다"() {
    when:
    def defaults = LoadParams.defaults()

    then: "화면에서 조건을 바꾸지 않아도 두 구성을 비교한다"
    defaults.mode() == BOTH
    defaults.readRatio() == 0.8d
  }
}
