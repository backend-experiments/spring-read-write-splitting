package experiment.readsplit.web;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import experiment.readsplit.load.LoadRunner.Cpu;
import experiment.readsplit.load.LoadRunner.Run;
import experiment.readsplit.load.ConfigurationResult;
import experiment.readsplit.load.ConfigurationResult.Latency;

final class ReportHtml {

  private ReportHtml() {}

  static String render(Run run) {
    var p = run.params();
    var sb = new StringBuilder();
    sb.append("""
        <!doctype html><html lang="ko"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>읽기 분리 측정 보고서</title><style>%s</style></head><body><main>
        <h1>읽기 분리 측정 보고서 <span class="muted">%s</span></h1>
        %s
        <h2>1. 조건</h2>
        <table><tbody>
        <tr><th>비교한 구성</th><td>단일 DB: 조회와 쓰기를 모두 소스로 보냅니다.<br>읽기 분리: 읽기 전용 트랜잭션을 레플리카로, 나머지를 소스로 보냅니다.</td></tr>
        <tr><th>부하</th><td>동시 작업자 %d개, 구성마다 %d초. 측정 전 %d초의 준비 부하는 결과에서 제외합니다.</td></tr>
        <tr><th>실행 순서</th><td>%s</td></tr>
        <tr><th>연산</th><td>조회 %.0f%%: 최근 주문 %,d건의 건수와 금액 합계를 읽기 전용 트랜잭션에서 집계합니다.<br>쓰기 %.0f%%: 주문 1건을 저장합니다.</td></tr>
        <tr><th>커넥션 풀</th><td>서버당 %d개</td></tr>
        <tr><th>도착 서버 집계</th><td>각 MySQL 의 문장 이력(<code>performance_schema.events_statements_history_long</code>)을 실행 직전에 비우고 실행 뒤에 집계합니다.</td></tr>
        </tbody></table>

        <h2>2. 결과</h2>
        """.formatted(CSS, run.finishedAt().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")), tiles(run),
        p.concurrency(), p.durationSec(), experiment.readsplit.load.LoadRunner.WARMUP_SEC,
        String.join(", ", run.results().stream().map(ConfigurationResult::configuration).toList()),
        p.readRatio() * 100, p.scanRows(), (1 - p.readRatio()) * 100, run.poolSize()));

    sb.append("<section class=\"cards\">");
    for (var r : run.results()) sb.append(card(r));
    sb.append("</section>");

    sb.append("<h3>성공 기준 대조</h3><table><thead><tr><th></th><th>기준</th><th>실측</th><th>판정</th></tr></thead><tbody>");
    for (var r : run.results()) criteria(sb, r);
    sb.append("</tbody></table>");

    sb.append("<h3>조회가 도착한 서버</h3>");
    for (var r : run.results()) sb.append(bar(r));

    sb.append(charts(run));

    sb.append("<h3>세부 수치</h3><table><thead><tr><th></th>");
    for (var r : run.results()) sb.append("<th>").append(r.configuration()).append("</th>");
    sb.append("</tr></thead><tbody>");
    row(sb, run, "처리량 (ops/s)", r -> fmt(r.opsPerSec()));
    row(sb, run, "조회 · 쓰기 건수", r -> "%,d · %,d".formatted(r.reads(), r.writes()));
    row(sb, run, "오류", r -> r.errors() == 0 ? "0" : r.errors() + " <span class=\"muted\">" + esc(r.firstError()) + "</span>");
    row(sb, run, "조회 지연 p50 · p95 · p99 · max (ms)", r -> lat(r.readLatency()));
    row(sb, run, "쓰기 지연 p50 · p95 · p99 · max (ms)", r -> lat(r.writeLatency()));
    row(sb, run, "앱에서 확인한 조회 서버 (소스 · 레플리카)", r -> "%,d · %,d".formatted(r.appReadsOnSource(), r.appReadsOnReplica()));
    row(sb, run, "소스에서 집계한 조회 · 쓰기", r -> "%,d · %,d".formatted(r.source().selects(), r.source().inserts()));
    row(sb, run, "레플리카에서 집계한 조회 · 쓰기", r -> "%,d · %,d".formatted(r.replica().selects(), r.replica().inserts()));
    row(sb, run, "문장 이력 기록 수 / 상한 (소스 · 레플리카)", r -> "%,d · %,d / %,d".formatted(r.sourceHistory().recorded(), r.replicaHistory().recorded(), r.sourceHistory().capacity()));
    row(sb, run, "최대 복제 지연 (초)", r -> r.maxLagSec() < 0 ? "복제 없음" : String.valueOf(r.maxLagSec()));
    if (!run.cpu().isEmpty()) {
      row(sb, run, "CPU 평균 (소스 · 레플리카)", r -> Optional.ofNullable(run.cpu().get(r.configuration()))
          .map(c -> "%.1f%% · %.1f%% <span class=\"muted\">(%d회 측정)</span>".formatted(c.source(), c.replica(), c.samples())).orElse("-"));
    }
    sb.append("</tbody></table>");

    sb.append("</main></body></html>");
    return sb.toString();
  }

  private static void criteria(StringBuilder sb, ConfigurationResult r) {
    boolean single = r.configuration().equals(ConfigurationResult.SINGLE_DB);
    double share = r.replicaShareOfReads();
    boolean shareOk = single ? share == 0 : share == 1;
    boolean cleanOk = r.replica().inserts() == 0 && r.errors() == 0;
    sb.append("<tr><th>%s</th><td>레플리카 비율 %s</td><td>%.1f%%</td><td>%s</td></tr>".formatted(
        r.configuration(), single ? "0%" : "100%", share * 100, mark(shareOk)));
    sb.append("<tr><th>%s</th><td>레플리카 쓰기 0 · 오류 0</td><td>%,d · %,d</td><td>%s</td></tr>".formatted(
        r.configuration(), r.replica().inserts(), r.errors(), mark(cleanOk)));
  }

  private static String mark(boolean ok) {
    return ok ? "<span class=\"pass\">충족</span>" : "<span class=\"fail\">미충족</span>";
  }

  private static String card(ConfigurationResult r) {
    String tone = r.configuration().equals(ConfigurationResult.SINGLE_DB) ? "" : r.replicaShareOfReads() == 1 && r.replica().inserts() == 0 ? "ok" : "bad";
    return """
        <div class="card %s"><div class="label">%s</div><div class="big">%.0f%%</div>
        <div class="muted">레플리카에 도착한 조회 비율</div><p>%s</p></div>""".formatted(
        tone, r.configuration(), r.replicaShareOfReads() * 100, esc(r.verdict()));
  }

  private static String bar(ConfigurationResult r) {
    long s = r.source().selects(), rep = r.replica().selects(), t = Math.max(1, s + rep);
    return "<div class=\"barrow\"><div class=\"barname\">%s</div><div class=\"bar\">%s%s</div></div>".formatted(
        r.configuration(), segment("src", "소스", s, t), segment("rep", "레플리카", rep, t));
  }

  private static String segment(String css, String label, long count, long total) {
    if (count == 0) return "";
    return "<div class=\"seg %s\" style=\"width:%.2f%%\">%s %,d</div>".formatted(css, count * 100.0 / total, label, count);
  }

  private static void row(StringBuilder sb, Run run, String label, java.util.function.Function<ConfigurationResult, String> f) {
    sb.append("<tr><th>").append(label).append("</th>");
    for (var r : run.results()) sb.append("<td>").append(f.apply(r)).append("</td>");
    sb.append("</tr>");
  }

  private static String lat(Latency l) {
    return "%s · %s · %s · %s".formatted(fmt(l.p50()), fmt(l.p95()), fmt(l.p99()), fmt(l.max()));
  }

  private static String fmt(double v) { return v == Math.rint(v) ? "%,.0f".formatted(v) : "%,.2f".formatted(v); }

  private static String esc(String s) {
    return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  private static Optional<ConfigurationResult> find(Run run, String name) {
    return run.results().stream().filter(r -> r.configuration().equals(name)).findFirst();
  }

  private static String tiles(Run run) {
    var single = find(run, ConfigurationResult.SINGLE_DB);
    var split = find(run, ConfigurationResult.READ_SPLIT);
    if (single.isEmpty() || split.isEmpty()) return "";
    var b = single.get();
    var f = split.get();
    var sb = new StringBuilder("<section class=\"tiles\">");
    sb.append(tile("레플리카에 도착한 조회", "%.0f%%".formatted(b.replicaShareOfReads() * 100), "%.0f%%".formatted(f.replicaShareOfReads() * 100), ""));
    sb.append(tile("쓰기 지연 p50", fmt(b.writeLatency().p50()), fmt(f.writeLatency().p50()) + " ms", change(b.writeLatency().p50(), f.writeLatency().p50())));
    sb.append(tile("쓰기 지연 p99", fmt(b.writeLatency().p99()), fmt(f.writeLatency().p99()) + " ms", change(b.writeLatency().p99(), f.writeLatency().p99())));
    sb.append(tile("처리량", "%.0f".formatted(b.opsPerSec()), "%.0f ops/s".formatted(f.opsPerSec()), change(b.opsPerSec(), f.opsPerSec())));
    Cpu bc = run.cpu().get(ConfigurationResult.SINGLE_DB), fc = run.cpu().get(ConfigurationResult.READ_SPLIT);
    if (bc != null && fc != null) {
      sb.append(tile("소스 CPU", "%.0f%%".formatted(bc.source()), "%.0f%%".formatted(fc.source()), ""));
    }
    return sb.append("</section><p class=\"muted small\">값은 단일 DB → 읽기 분리 순서입니다.</p>").toString();
  }

  private static String tile(String label, String before, String after, String change) {
    return """
        <div class="tile"><div class="tlabel">%s</div><div class="tval"><span class="before">%s</span> → <b>%s</b></div><div class="tchange">%s</div></div>"""
        .formatted(label, before, after, change);
  }

  private static String change(double before, double after) {
    if (before == 0) return "";
    double pct = (after - before) / before * 100;
    return "%s%.0f%%".formatted(pct > 0 ? "+" : "", pct);
  }

  private record Series(String name, String css, double[] xs, double[] ys) {}

  private static String charts(Run run) {
    if (run.results().isEmpty()) return "";
    var curve = new ArrayList<Series>();
    var ops = new ArrayList<Series>();
    var writeP99 = new ArrayList<Series>();
    double[] pxs = java.util.Arrays.stream(ConfigurationResult.CURVE_PERCENTILES).map(ReportHtml::nines).toArray();
    for (var r : run.results()) {
      String css = r.configuration().equals(ConfigurationResult.SINGLE_DB) ? "src" : "rep";
      curve.add(new Series(r.configuration(), css, pxs, r.writeLatency().curve()));
      double[] secs = r.timeline().stream().mapToDouble(ConfigurationResult.Second::sec).toArray();
      ops.add(new Series(r.configuration(), css, secs, r.timeline().stream().mapToDouble(ConfigurationResult.Second::ops).toArray()));
      writeP99.add(new Series(r.configuration(), css, secs, r.timeline().stream().mapToDouble(ConfigurationResult.Second::writeP99).toArray()));
    }
    double[] ticks = {nines(0), nines(50), nines(90), nines(99), nines(99.9)};
    String[] tickLabels = {"0%", "50%", "90%", "99%", "99.9%"};
    int dur = run.params().durationSec();
    List<Double> timeTicks = new ArrayList<>();
    for (int t = 0; t <= dur; t += Math.max(5, dur / 6)) timeTicks.add((double) t);
    if (timeTicks.get(timeTicks.size() - 1) < dur) timeTicks.add((double) dur);
    double[] tt = timeTicks.stream().mapToDouble(Double::doubleValue).toArray();
    String[] tl = timeTicks.stream().map(t -> "%.0f초".formatted(t)).toArray(String[]::new);
    return "<h3>쓰기 지연 백분위 분포 <span class=\"muted\">(HdrHistogram 형식)</span></h3>"
        + chart(curve, ticks, tickLabels, "ms")
        + "<p class=\"muted small\">가로축은 백분위(오른쪽일수록 드문 느린 요청), 세로축은 지연입니다.<br>작업자가 응답을 받고 다음 요청을 보내는 닫힌 루프라 "
        + "서버가 느려진 동안 요청을 덜 보냅니다(coordinated omission).<br>그래서 긴 지연은 실제보다 짧게 측정될 수 있습니다.</p>"
        + "<h3>초당 처리량 <span class=\"muted\">(Gatling 형식, 시간 순)</span></h3>"
        + chart(ops, tt, tl, "ops/s")
        + "<h3>초당 쓰기 지연 p99</h3>"
        + chart(writeP99, tt, tl, "ms")
        + "<p class=\"muted small\">실행 중에 값이 안정적이었는지 확인합니다.</p>";
  }

  private static double nines(double percentile) {
    return -Math.log10(1 - Math.min(percentile, 99.9) / 100);
  }

  private static String chart(List<Series> series, double[] xTicks, String[] xTickLabels, String unit) {
    int w = 760, h = 280, left = 56, right = 16, top = 36, bottom = 36;
    double xMin = xTicks[0], xMax = xTicks[xTicks.length - 1];
    double yMax = series.stream().flatMapToDouble(s -> java.util.Arrays.stream(s.ys())).max().orElse(1);
    double step = niceStep(yMax / 4);
    yMax = Math.max(step, Math.ceil(yMax / step) * step);
    double pw = w - left - right, ph = h - top - bottom;
    var sb = new StringBuilder("<svg class=\"chart\" viewBox=\"0 0 %d %d\" role=\"img\">".formatted(w, h));
    for (double y = 0; y <= yMax + step / 2; y += step) {
      double py = top + ph - y / yMax * ph;
      sb.append("<line class=\"grid\" x1=\"%d\" x2=\"%d\" y1=\"%.1f\" y2=\"%.1f\"/>".formatted(left, w - right, py, py));
      sb.append("<text class=\"axis\" x=\"%d\" y=\"%.1f\" text-anchor=\"end\">%s</text>".formatted(left - 6, py + 4, fmt(y)));
    }
    for (int i = 0; i < xTicks.length; i++) {
      double px = left + (xTicks[i] - xMin) / (xMax - xMin) * pw;
      sb.append("<text class=\"axis\" x=\"%.1f\" y=\"%d\" text-anchor=\"middle\">%s</text>".formatted(px, h - 12, xTickLabels[i]));
    }
    sb.append("<text class=\"axis\" x=\"%d\" y=\"%d\">%s</text>".formatted(left - 50, top - 8, unit));
    int legendX = w - right - 160;
    for (var s : series) {
      var pts = new StringBuilder();
      for (int i = 0; i < s.xs().length; i++) {
        double px = left + (s.xs()[i] - xMin) / (xMax - xMin) * pw;
        double py = top + ph - s.ys()[i] / yMax * ph;
        pts.append("%.1f,%.1f ".formatted(px, py));
      }
      sb.append("<polyline class=\"ln %s\" points=\"%s\"/>".formatted(s.css(), pts.toString().trim()));
      sb.append("<rect class=\"sw %s\" x=\"%d\" y=\"%d\" width=\"12\" height=\"4\"/>".formatted(s.css(), legendX, 10));
      sb.append("<text class=\"axis\" x=\"%d\" y=\"%d\">%s</text>".formatted(legendX + 16, 15, s.name()));
      legendX += 80;
    }
    return sb.append("</svg>").toString();
  }

  private static double niceStep(double raw) {
    if (raw <= 0) return 1;
    double mag = Math.pow(10, Math.floor(Math.log10(raw)));
    double n = raw / mag;
    return (n <= 1 ? 1 : n <= 2 ? 2 : n <= 5 ? 5 : 10) * mag;
  }

  private static final String CSS = """
      :root{--bg:#fff;--fg:#1d1f23;--muted:#6b7280;--line:#e5e7eb;--card:#f8fafc;--src:#f97316;--rep:#2563eb;--ok:#16a34a;--bad:#dc2626}
      @media (prefers-color-scheme:dark){:root{--bg:#111318;--fg:#e5e7eb;--muted:#9ca3af;--line:#2a2f3a;--card:#181b22}}
      body{margin:0;background:var(--bg);color:var(--fg);font:15px/1.6 -apple-system,BlinkMacSystemFont,"Apple SD Gothic Neo",sans-serif}
      main{max-width:960px;margin:0 auto;padding:24px 16px}h1{font-size:22px;margin:0 0 4px}h2{font-size:17px;margin:28px 0 10px}
      .muted{color:var(--muted);font-weight:400}code{font-size:13px}
      .cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(260px,1fr));gap:12px;margin-top:16px}
      .card{background:var(--card);border:1px solid var(--line);border-left:5px solid var(--muted);border-radius:8px;padding:14px 16px}
      .card.ok{border-left-color:var(--ok)}.card.bad{border-left-color:var(--bad)}.card p{margin:8px 0 0}
      .label{font-weight:700;text-transform:uppercase;letter-spacing:.04em}.big{font-size:34px;font-weight:700}
      .barrow{display:flex;align-items:center;gap:10px;margin:8px 0}.barname{width:80px;font-weight:700}
      .bar{flex:1;display:flex;height:30px;border-radius:6px;overflow:hidden;background:var(--line)}
      .seg{color:#fff;font-size:13px;display:flex;align-items:center;padding:0 8px;white-space:nowrap;overflow:hidden}
      .src{background:var(--src)}.rep{background:var(--rep)}
      table{width:100%;border-collapse:collapse;font-size:14px}th,td{border-bottom:1px solid var(--line);padding:7px 8px;text-align:left;vertical-align:top}
      thead th{font-weight:700}tbody th{font-weight:400;color:var(--muted);width:30%}h3{font-size:15px;margin:20px 0 8px}
      .pass{color:var(--ok);font-weight:700}.fail{color:var(--bad);font-weight:700}
      .small{font-size:13px}
      .tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:10px;margin:16px 0 4px}
      .tile{background:var(--card);border:1px solid var(--line);border-radius:8px;padding:12px 14px}
      .tlabel{font-size:13px;color:var(--muted)}.tval{font-size:19px;margin-top:2px}.before{color:var(--muted)}
      .tchange{font-size:13px;color:var(--muted);min-height:1em}
      .chart{width:100%;height:auto;display:block;margin:4px 0}
      .chart .grid{stroke:var(--line);stroke-width:1}.chart .axis{fill:var(--muted);font-size:11px}
      .chart .ln{fill:none;stroke-width:2.2;stroke-linejoin:round}.chart .ln.src{stroke:var(--src)}.chart .ln.rep{stroke:var(--rep)}
      .chart .sw.src{fill:var(--src)}.chart .sw.rep{fill:var(--rep)}
      """;
}
