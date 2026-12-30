package experiment.readsplit.load;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import experiment.readsplit.datasource.DatabaseProperties;
import experiment.readsplit.load.LoadParams.Mode;
import experiment.readsplit.order.SingleDbOrderOperations;
import experiment.readsplit.order.ReadSplitOrderOperations;
import experiment.readsplit.order.OrderOperations;
import org.springframework.stereotype.Component;

@Component
public class LoadRunner {

  public static final int WARMUP_SEC = 5;

  private final SingleDbOrderOperations singleDb;
  private final ReadSplitOrderOperations readSplit;
  private final ServerProbe probe;
  private final DatabaseProperties db;
  private final ExecutorService runnerThread = Executors.newSingleThreadExecutor();
  private final AtomicReference<Progress> progress = new AtomicReference<>(Progress.idle());
  private final List<Run> runs = new CopyOnWriteArrayList<>();

  public LoadRunner(SingleDbOrderOperations singleDb, ReadSplitOrderOperations readSplit, ServerProbe probe, DatabaseProperties db) {
    this.singleDb = singleDb;
    this.readSplit = readSplit;
    this.probe = probe;
    this.db = db;
  }

  public synchronized boolean start(LoadParams params) {
    if (progress.get().running()) return false;
    progress.set(new Progress(true, "준비", 0, params.durationSec(), 0, null));
    runnerThread.submit(() -> {
      try {
        var results = new ArrayList<ConfigurationResult>();
        // why: 실행 순서가 결과에 준 영향을 확인하려고 회차마다 먼저 실행할 구성을 바꾼다
        var order = params.readSplitFirst() ? List.of(Mode.READ_SPLIT, Mode.SINGLE_DB) : List.of(Mode.SINGLE_DB, Mode.READ_SPLIT);
        for (var mode : order) {
          if (params.mode() != Mode.BOTH && params.mode() != mode) continue;
          results.add(mode == Mode.SINGLE_DB ? runConfiguration(ConfigurationResult.SINGLE_DB, singleDb, "single_db", params)
              : runConfiguration(ConfigurationResult.READ_SPLIT, readSplit, "read_split", params));
        }
        runs.add(0, new Run(runs.size() + 1, LocalDateTime.now(), params, db.poolSize(), results, new ConcurrentHashMap<>()));
        progress.set(Progress.idle());
      } catch (Exception e) {
        progress.set(new Progress(false, "실패", 0, 0, 0, e.getMessage()));
      }
    });
    return true;
  }

  public ConfigurationResult runConfiguration(String name, OrderOperations ops, String schema, LoadParams params) throws InterruptedException {
    return runConfiguration(name, ops, schema, params, WARMUP_SEC);
  }

  public ConfigurationResult runConfiguration(String name, OrderOperations ops, String schema, LoadParams params, int warmupSec) throws InterruptedException {
    warmUp(name, ops, params, warmupSec);
    probe.resetHistory(db.source());
    probe.resetHistory(db.replica());
    var srcBefore = probe.counts(db.source(), schema);
    var repBefore = probe.counts(db.replica(), schema);
    var ops$ = new AtomicLong();
    var maxLag = new AtomicLong(-1);
    long start = System.nanoTime();
    long deadline = start + params.durationSec() * 1_000_000_000L;

    var pool = Executors.newFixedThreadPool(params.concurrency());
    var workers = new ArrayList<Future<Worker>>();
    for (int i = 0; i < params.concurrency(); i++) {
      workers.add(pool.submit(() -> new Worker(params.durationSec()).loop(ops, params, start, deadline, ops$)));
    }
    while (System.nanoTime() < deadline) {
      maxLag.accumulateAndGet(probe.replicaLagSeconds(), Math::max);
      long elapsed = (System.nanoTime() - start) / 1_000_000_000L;
      progress.set(new Progress(true, name, elapsed, params.durationSec(), ops$.get(), null));
      Thread.sleep(500);
    }
    // why: 측정 시간이 끝난 뒤의 CPU 사용률이 측정값에 섞이지 않도록 단계를 구분한다
    progress.set(new Progress(true, name + " 집계", params.durationSec(), params.durationSec(), ops$.get(), null));
    pool.shutdown();
    pool.awaitTermination(60, TimeUnit.SECONDS);
    long elapsedMs = (System.nanoTime() - start) / 1_000_000;

    var merged = new Worker(params.durationSec());
    for (var f : workers) {
      try { merged.absorb(f.get()); } catch (ExecutionException e) { merged.fail(e.getCause()); }
    }
    // why: 응답을 보낸 직후의 문장이 이력에 기록될 때까지 기다린다
    Thread.sleep(500);
    var src = probe.counts(db.source(), schema).minus(srcBefore);
    var rep = probe.counts(db.replica(), schema).minus(repBefore);
    long total = merged.reads + merged.writes;
    // why: Latency.of 가 지연 배열을 제자리 정렬한다. 초 단위 기록은 정렬 전 순서를 사용하므로 먼저 만든다
    var timeline = merged.timeline();
    return new ConfigurationResult(name, elapsedMs, merged.reads, merged.writes, merged.errors, merged.firstError,
        Math.round(total * 10_000.0 / elapsedMs) / 10.0,
        ConfigurationResult.Latency.of(merged.readNanos, merged.readN), ConfigurationResult.Latency.of(merged.writeNanos, merged.writeN),
        merged.onSource, merged.onReplica, src, rep, probe.statementHistory(db.source()), probe.statementHistory(db.replica()), maxLag.get(), timeline);
  }

  // why: 먼저 실행한 구성에만 JVM · 커넥션 풀 초기화 비용이 포함되지 않게 구성마다 준비 부하를 발생시키고 결과에서 제외한다
  private void warmUp(String name, OrderOperations ops, LoadParams params, int warmupSec) throws InterruptedException {
    if (warmupSec <= 0) return;
    progress.set(new Progress(true, name + " 준비", 0, warmupSec, 0, null));
    long start = System.nanoTime();
    long deadline = start + warmupSec * 1_000_000_000L;
    var pool = Executors.newFixedThreadPool(params.concurrency());
    for (int i = 0; i < params.concurrency(); i++) {
      pool.submit(() -> new Worker(warmupSec).loop(ops, params, start, deadline, new AtomicLong()));
    }
    pool.shutdown();
    if (!pool.awaitTermination(warmupSec + 60L, TimeUnit.SECONDS)) {
      pool.shutdownNow();
      throw new IllegalStateException("준비 부하가 제시간에 끝나지 않아 측정을 시작하지 않습니다.");
    }
  }

  public Progress progress() { return progress.get(); }

  public List<Run> runs() { return runs; }

  public boolean attachCpu(int runId, Map<String, Cpu> cpu) {
    var run = runs.stream().filter(r -> r.id() == runId).findFirst();
    run.ifPresent(r -> r.cpu().putAll(cpu));
    return run.isPresent();
  }

  public record Progress(boolean running, String stage, long elapsedSec, long totalSec, long ops, String error) {
    static Progress idle() { return new Progress(false, "대기", 0, 0, 0, null); }
  }

  public record Run(int id, LocalDateTime finishedAt, LoadParams params, int poolSize, List<ConfigurationResult> results,
                    Map<String, Cpu> cpu) {}

  public record Cpu(double source, double replica, int samples) {}

  // why: 지연 시간은 작업자마다 자기 배열에 저장하고 실행 뒤에 합친다. 공유 자료구조에 기록하면 기록할 때의 경합이 지연에 포함된다
  static final class Worker {
    long reads, writes, errors, onSource, onReplica;
    String firstError;
    long[] readNanos = new long[1024], writeNanos = new long[256], writeAtSec = new long[256];
    int readN, writeN;
    final int[] opsPerSec;

    Worker(int durationSec) { opsPerSec = new int[durationSec + 1]; }

    Worker loop(OrderOperations ops, LoadParams p, long start, long deadline, AtomicLong counter) {
      var rnd = ThreadLocalRandom.current();
      while (System.nanoTime() < deadline) {
        long t0 = System.nanoTime();
        try {
          if (rnd.nextDouble() < p.readRatio()) {
            var r = ops.aggregateRecent(p.scanRows());
            if (r.serverId() == OrderOperations.SOURCE_ID) onSource++; else onReplica++;
            readNanos = put(readNanos, readN++, System.nanoTime() - t0);
            reads++;
          } else {
            ops.place();
            writeAtSec = put(writeAtSec, writeN, secondOf(t0, start));
            writeNanos = put(writeNanos, writeN++, System.nanoTime() - t0);
            writes++;
          }
        } catch (RuntimeException e) {
          errors++;
          if (firstError == null) firstError = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        opsPerSec[secondOf(t0, start)]++;
        counter.incrementAndGet();
      }
      return this;
    }

    private int secondOf(long t, long start) {
      return (int) Math.min(opsPerSec.length - 1, (t - start) / 1_000_000_000L);
    }

    List<ConfigurationResult.Second> timeline() {
      var perSec = new ArrayList<ConfigurationResult.Second>();
      for (int sec = 0; sec < opsPerSec.length - 1; sec++) {
        final int s = sec;
        long[] lat = java.util.stream.IntStream.range(0, writeN).filter(i -> writeAtSec[i] == s)
            .mapToLong(i -> writeNanos[i]).sorted().toArray();
        double p99 = lat.length == 0 ? 0 : Math.round(lat[Math.min(lat.length - 1, (int) (lat.length * 0.99))] / 10_000.0) / 100.0;
        perSec.add(new ConfigurationResult.Second(sec, opsPerSec[sec], p99));
      }
      return perSec;
    }

    void absorb(Worker w) {
      reads += w.reads; writes += w.writes; errors += w.errors; onSource += w.onSource; onReplica += w.onReplica;
      for (int i = 0; i < opsPerSec.length; i++) opsPerSec[i] += w.opsPerSec[i];
      writeAtSec = concat(writeAtSec, writeN, w.writeAtSec, w.writeN);
      if (firstError == null) firstError = w.firstError;
      readNanos = concat(readNanos, readN, w.readNanos, w.readN); readN += w.readN;
      writeNanos = concat(writeNanos, writeN, w.writeNanos, w.writeN); writeN += w.writeN;
    }

    void fail(Throwable t) {
      errors++;
      if (firstError == null) firstError = String.valueOf(t);
    }

    private static long[] put(long[] a, int i, long v) {
      if (i == a.length) a = Arrays.copyOf(a, a.length * 2);
      a[i] = v;
      return a;
    }

    private static long[] concat(long[] a, int an, long[] b, int bn) {
      long[] r = Arrays.copyOf(a, Math.max(an + bn, 1));
      System.arraycopy(b, 0, r, an, bn);
      return r;
    }
  }
}
