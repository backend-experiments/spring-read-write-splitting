package experiment.readsplit.web

import static experiment.readsplit.load.LoadParams.Mode.BOTH

import java.time.LocalDateTime
import experiment.readsplit.load.LoadParams
import experiment.readsplit.load.LoadRunner.Run
import experiment.readsplit.load.ServerProbe.Counts
import experiment.readsplit.load.ServerProbe.StatementHistory
import experiment.readsplit.load.ConfigurationResult
import experiment.readsplit.load.ConfigurationResult.Latency
import experiment.readsplit.load.ConfigurationResult.Second
import spock.lang.Specification

class ReportHtmlSpec extends Specification {

  static ConfigurationResult result(String name, int durationSec) {
    def timeline = (0..<durationSec).collect { new Second(it, 100, 10.0d) }
    new ConfigurationResult(name, durationSec * 1000L, 80, 20, 0, null, 100, Latency.NONE, Latency.NONE, 0, 0,
        new Counts(0, 20), new Counts(80, 0),
        new StatementHistory(1, 10), new StatementHistory(1, 10), 0, timeline)
  }

  def "실행 시간이 눈금 간격의 배수가 아니어도 시간 그래프의 마지막 눈금은 실행 시간이다"() {
    given:
    def params = new LoadParams(BOTH, 4, 7, 0.8, 1000, false)
    def run = new Run(1, LocalDateTime.now(), params, 40, [result("단일 DB", 7), result("읽기 분리", 7)], [:])

    when:
    def html = ReportHtml.render(run)

    then:
    html.contains(">7초<")
    !html.contains(">10초<")
  }
}
