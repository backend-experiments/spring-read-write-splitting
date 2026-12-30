package experiment.readsplit.load;

public record LoadParams(Mode mode, int concurrency, int durationSec, double readRatio, int scanRows,
                         boolean readSplitFirst) {

  public enum Mode { BOTH, SINGLE_DB, READ_SPLIT }

  public static LoadParams defaults() {
    return new LoadParams(Mode.BOTH, 32, 30, 0.8, 20_000, false);
  }

  public LoadParams {
    if (mode == null) mode = Mode.BOTH;
    if (concurrency < 1 || concurrency > 256) throw new IllegalArgumentException("동시 작업자는 1~256");
    if (durationSec < 3 || durationSec > 300) throw new IllegalArgumentException("실행 시간은 3~300초");
    if (readRatio < 0 || readRatio > 1) throw new IllegalArgumentException("조회 비율은 0~1");
    if (scanRows < 1 || scanRows > 200_000) throw new IllegalArgumentException("집계 건수는 1~200,000");
  }
}
