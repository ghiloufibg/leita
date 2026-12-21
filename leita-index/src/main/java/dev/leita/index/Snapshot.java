package dev.leita.index;

import dev.leita.core.Mapping;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An immutable point-in-time view of the index that searches run against. It holds a reference on
 * every segment it lists, so merges can retire segments without pulling them from under a search.
 * Always release it, ideally with try-with-resources.
 */
public final class Snapshot implements AutoCloseable {

  private final List<SegmentReader> readers;
  private final List<DiskSegment> segments;
  private final Mapping mapping;
  private final long version;
  private final AtomicInteger references = new AtomicInteger(1);

  Snapshot(
      final List<SegmentReader> readers,
      final List<DiskSegment> segments,
      final Mapping mapping,
      final long version) {
    this.readers = List.copyOf(readers);
    this.segments = List.copyOf(segments);
    this.mapping = mapping;
    this.version = version;
    for (final DiskSegment segment : segments) {
      segment.incRef();
    }
  }

  public List<SegmentReader> readers() {
    return readers;
  }

  public Mapping mapping() {
    return mapping;
  }

  /** Increases with every published snapshot. */
  public long version() {
    return version;
  }

  public int numDocs() {
    int total = 0;
    for (final SegmentReader reader : readers) {
      total += reader.numDocs();
    }
    return total;
  }

  boolean tryIncRef() {
    while (true) {
      final int current = references.get();
      if (current <= 0) {
        return false;
      }
      if (references.compareAndSet(current, current + 1)) {
        return true;
      }
    }
  }

  public void decRef() {
    if (references.decrementAndGet() == 0) {
      segments.forEach(DiskSegment::decRef);
    }
  }

  @Override
  public void close() {
    decRef();
  }
}
