package dev.leita.core;

public record IndexSettings(
    long refreshIntervalMillis,
    Durability durability,
    int maxDocumentBytes,
    int mergeFactor,
    int maxMergedSegmentDocs,
    int searchThreads) {

  public enum Durability {
    /** Every acknowledged write batch is fsynced to the translog before it returns. */
    REQUEST,
    /** Writes reach the OS but are only fsynced on flush. */
    ASYNC
  }

  public static IndexSettings defaults() {
    return new IndexSettings(
        1000,
        Durability.REQUEST,
        10 * 1024 * 1024,
        8,
        5_000_000,
        Math.max(2, Runtime.getRuntime().availableProcessors()));
  }

  public IndexSettings withRefreshIntervalMillis(final long millis) {
    return new IndexSettings(
        millis, durability, maxDocumentBytes, mergeFactor, maxMergedSegmentDocs, searchThreads);
  }

  public IndexSettings withDurability(final Durability newDurability) {
    return new IndexSettings(
        refreshIntervalMillis,
        newDurability,
        maxDocumentBytes,
        mergeFactor,
        maxMergedSegmentDocs,
        searchThreads);
  }

  public IndexSettings withMaxDocumentBytes(final int bytes) {
    return new IndexSettings(
        refreshIntervalMillis, durability, bytes, mergeFactor, maxMergedSegmentDocs, searchThreads);
  }

  public IndexSettings withMergeFactor(final int factor) {
    return new IndexSettings(
        refreshIntervalMillis,
        durability,
        maxDocumentBytes,
        factor,
        maxMergedSegmentDocs,
        searchThreads);
  }
}
