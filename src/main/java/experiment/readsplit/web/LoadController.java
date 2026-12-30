package experiment.readsplit.web;

import java.util.List;
import java.util.Map;
import experiment.readsplit.load.LoadParams;
import experiment.readsplit.load.LoadRunner;
import experiment.readsplit.load.ServerProbe;
import experiment.readsplit.order.SingleDbOrderOperations;
import experiment.readsplit.order.ReadSplitOrderOperations;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class LoadController {

  private final LoadRunner runner;
  private final SingleDbOrderOperations singleDb;
  private final ReadSplitOrderOperations readSplit;
  private final ServerProbe probe;

  public LoadController(LoadRunner runner, SingleDbOrderOperations singleDb, ReadSplitOrderOperations readSplit, ServerProbe probe) {
    this.runner = runner;
    this.singleDb = singleDb;
    this.readSplit = readSplit;
    this.probe = probe;
  }

  @GetMapping("/api/defaults")
  public LoadParams defaults() { return LoadParams.defaults(); }

  @GetMapping("/api/check")
  public Map<String, Object> check() {
    return Map.of("singleDbReadOnlyServerId", singleDb.readOnlyServerId(), "readSplitReadOnlyServerId", readSplit.readOnlyServerId(),
        "replicaLagSec", probe.replicaLagSeconds(), "replicaReady", probe.initialDataReplicated());
  }

  @PostMapping("/api/runs")
  public ResponseEntity<?> start(@RequestBody LoadParams params) {
    return runner.start(params) ? ResponseEntity.accepted().build()
        : ResponseEntity.status(409).body(Map.of("error", "이미 실행 중"));
  }

  @PostMapping("/api/runs/{id}/cpu")
  public ResponseEntity<?> cpu(@PathVariable int id, @RequestBody Map<String, LoadRunner.Cpu> cpu) {
    return runner.attachCpu(id, cpu) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
  }

  @GetMapping("/api/progress")
  public LoadRunner.Progress progress() { return runner.progress(); }

  @GetMapping("/api/runs")
  public List<LoadRunner.Run> runs() { return runner.runs(); }

  @GetMapping(value = "/report.html", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
  public ResponseEntity<String> report(@RequestParam(required = false) Integer id) {
    var run = runner.runs().stream().filter(r -> id == null || r.id() == id).findFirst();
    return run.map(r -> ResponseEntity.ok(ReportHtml.render(r)))
        .orElse(ResponseEntity.status(404).body("<p>아직 실행 결과가 없습니다.</p>"));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
    return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
  }
}
