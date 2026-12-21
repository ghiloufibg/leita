package dev.leita.index;

import dev.leita.codec.ByteReader;
import dev.leita.codec.LiveDocsFormat;
import dev.leita.codec.ValueCodec;
import dev.leita.core.IndexSettings;
import dev.leita.core.LeitaCorruptionException;
import dev.leita.core.LeitaIndexException;
import dev.leita.core.LeitaMappingException;
import dev.leita.core.LeitaNotFoundException;
import dev.leita.core.Mapping;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.MemorySegment;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Owns one index directory: buffers writes in memory, makes them searchable on refresh, makes them
 * durable through the translog and commits, and merges segments in the background.
 *
 * <p>Writes are serialized by one lock; searches never take it, they read an immutable {@link
 * Snapshot}. Every write is validated, then appended to the translog, then applied, so after a
 * crash replaying the translog from the last commit restores every acknowledged write.
 */
public final class IndexWriter implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(IndexWriter.class);
  private static final Pattern SEGMENT_FILE =
      Pattern.compile("(s\\d+)\\.(si|tim|doc|pos|nrm|dvd|fdt)");
  private static final Pattern LIVE_FILE = Pattern.compile("(s\\d+)\\.(\\d+)\\.liv");
  private static final Pattern COMMIT_FILE = Pattern.compile("segments_(\\d+)(\\.tmp)?");
  private static final int MAX_ID_BYTES = 512;

  /** Outcome of one write: whether the id existed before, or why the write was rejected. */
  public record WriteResult(boolean existed, RuntimeException error) {

    public boolean failed() {
      return error != null;
    }
  }

  public record Stats(
      int segments,
      long liveDocs,
      long deletedDocs,
      long bufferedDocs,
      long sizeBytes,
      long commitGeneration,
      long translogGeneration) {}

  private static final class Entry {
    final DiskSegment segment;
    final MutableLiveDocs live;
    long deletionGeneration;
    boolean dirtyOnDisk;
    boolean merging;

    Entry(final DiskSegment segment, final MutableLiveDocs live, final long deletionGeneration) {
      this.segment = segment;
      this.live = live;
      this.deletionGeneration = deletionGeneration;
    }
  }

  private final Path dir;
  private final Path translogDir;
  private final IndexSettings settings;
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition mergesChanged = lock.newCondition();
  private final FileChannel lockChannel;
  private final FileLock fileLock;
  private final List<Entry> segments = new ArrayList<>();
  private final Set<String> unsynced = new HashSet<>();
  private final Map<String, DiskSegment> openSegments = new ConcurrentHashMap<>();
  // segments a merge is writing right now: not open yet, but not orphans either
  private final Set<String> inProgress = ConcurrentHashMap.newKeySet();
  private final ExecutorService mergeExecutor =
      Executors.newSingleThreadExecutor(daemon("leita-merge"));
  private final ExecutorService cleanupExecutor =
      Executors.newSingleThreadExecutor(daemon("leita-cleanup"));
  private ScheduledExecutorService refresher;

  private Mapping mapping;
  private MemoryIndex buffer = new MemoryIndex();
  private Translog translog;
  private volatile CommitPoint lastCommit;
  private volatile Snapshot snapshot;
  private long snapshotVersion;
  private long nextSegmentNumber;
  private boolean deletesSincePublish;
  private int runningMerges;
  private volatile boolean closed;

  private IndexWriter(final Path dir, final IndexSettings settings) {
    this.dir = dir;
    this.translogDir = dir.resolve("translog");
    this.settings = settings;
    try {
      Files.createDirectories(dir);
      this.lockChannel =
          FileChannel.open(
              dir.resolve("write.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
      FileLock acquired;
      try {
        acquired = lockChannel.tryLock();
      } catch (final OverlappingFileLockException e) {
        acquired = null;
      }
      if (acquired == null) {
        lockChannel.close();
        throw new LeitaIndexException("index " + dir + " is locked by another writer");
      }
      this.fileLock = acquired;
    } catch (final IOException e) {
      throw new UncheckedIOException("cannot open index directory " + dir, e);
    }
  }

  private static java.util.concurrent.ThreadFactory daemon(final String name) {
    return runnable -> {
      final Thread thread = new Thread(runnable, name);
      thread.setDaemon(true);
      return thread;
    };
  }

  /** Opens the index, creating it with the initial mapping or recovering it after a crash. */
  public static IndexWriter open(
      final Path dir, final IndexSettings settings, final Mapping initialMapping) {
    final IndexWriter writer = new IndexWriter(dir, settings);
    try {
      writer.recover(initialMapping);
      return writer;
    } catch (final RuntimeException e) {
      writer.abandon();
      throw e;
    }
  }

  private void abandon() {
    mergeExecutor.shutdownNow();
    cleanupExecutor.shutdownNow();
    if (translog != null) {
      translog.close();
    }
    for (final Entry entry : segments) {
      entry.segment.decRef();
    }
    releaseLock();
  }

  private void releaseLock() {
    try {
      fileLock.release();
      lockChannel.close();
    } catch (final IOException e) {
      LOG.warn("cannot release the write lock of {}", dir, e);
    }
  }

  private void recover(final Mapping initialMapping) {
    lock.lock();
    try {
      final Optional<CommitPoint> commit = CommitFormat.readLatest(dir);
      long translogFrom = 0;
      if (commit.isPresent()) {
        lastCommit = commit.get();
        mapping = lastCommit.mapping();
        nextSegmentNumber = lastCommit.nextSegmentNumber();
        translogFrom = lastCommit.translogGeneration();
        for (final CommitPoint.SegmentCommit sc : lastCommit.segments()) {
          segments.add(openCommitted(sc));
        }
      } else {
        mapping = initialMapping;
      }
      final List<Operation> pending = Translog.recover(translogDir, translogFrom);
      translog = Translog.open(translogDir, translogFrom);
      if (commit.isEmpty()) {
        writeCommit();
      }
      for (final Operation operation : pending) {
        replay(operation);
      }
      refreshLocked();
      cleanup();
      LOG.debug("recovered {} with {} translog operations", dir, pending.size());
    } finally {
      lock.unlock();
    }
    if (snapshot == null) {
      throw new LeitaIndexException("recovery produced no snapshot");
    }
    startRefresher();
    maybeMerge();
  }

  private Entry openCommitted(final CommitPoint.SegmentCommit commit) {
    final DiskSegment segment = openSegment(commit.name(), true);
    if (segment.maxDoc() != commit.maxDoc()) {
      segment.decRef();
      throw new LeitaCorruptionException(
          "segment "
              + commit.name()
              + " has "
              + segment.maxDoc()
              + " docs, commit expects "
              + commit.maxDoc());
    }
    MutableLiveDocs live = new MutableLiveDocs(segment.maxDoc());
    if (commit.deletionGeneration() > 0) {
      final LiveDocsFormat.Bits bits =
          LiveDocsFormat.read(
              dir.resolve(liveFileName(commit.name(), commit.deletionGeneration())));
      if (bits.maxDoc() != segment.maxDoc()) {
        segment.decRef();
        throw new LeitaCorruptionException(
            "live docs of " + commit.name() + " do not match the segment size");
      }
      live = MutableLiveDocs.fromWords(bits.words(), bits.maxDoc());
    }
    return new Entry(segment, live, commit.deletionGeneration());
  }

  private DiskSegment openSegment(final String name, final boolean verify) {
    final DiskSegment segment = DiskSegment.open(dir, name, verify);
    openSegments.put(name, segment);
    segment.setOnClose(
        () -> {
          openSegments.remove(name);
          scheduleCleanup();
        });
    return segment;
  }

  private void startRefresher() {
    if (settings.refreshIntervalMillis() <= 0) {
      return;
    }
    refresher = Executors.newSingleThreadScheduledExecutor(daemon("leita-refresh"));
    refresher.scheduleWithFixedDelay(
        () -> {
          try {
            refresh();
          } catch (final RuntimeException e) {
            if (!closed) {
              LOG.error("background refresh failed", e);
            }
          }
        },
        settings.refreshIntervalMillis(),
        settings.refreshIntervalMillis(),
        TimeUnit.MILLISECONDS);
  }

  // ---- writes

  public WriteResult index(final String id, final Map<String, Object> source) {
    return bulk(List.of(Operation.index(id, source))).get(0);
  }

  public WriteResult delete(final String id) {
    return bulk(List.of(Operation.delete(id))).get(0);
  }

  /**
   * Applies the operations in order and makes them durable together. A rejected operation (bad
   * mapping, oversize document) is reported in its result and does not stop the others.
   */
  public List<WriteResult> bulk(final List<Operation> operations) {
    lock.lock();
    try {
      ensureOpen();
      final List<WriteResult> results = new ArrayList<>();
      for (final Operation operation : operations) {
        try {
          results.add(new WriteResult(apply(operation, true), null));
        } catch (final LeitaMappingException | LeitaIndexException | LeitaNotFoundException e) {
          results.add(new WriteResult(false, e));
        }
      }
      if (settings.durability() == IndexSettings.Durability.REQUEST) {
        translog.sync();
      }
      return results;
    } finally {
      lock.unlock();
    }
  }

  private void replay(final Operation operation) {
    try {
      apply(operation, false);
    } catch (final LeitaMappingException | LeitaIndexException e) {
      LOG.warn("skipping unreplayable translog operation on [{}]", operation.id(), e);
    }
  }

  private boolean apply(final Operation operation, final boolean log) {
    validateId(operation.id());
    if (operation.type() == Operation.Type.UPDATE) {
      final Map<String, Object> current = currentSource(operation.id());
      if (current == null) {
        throw new LeitaNotFoundException("document [" + operation.id() + "] does not exist");
      }
      apply(Operation.index(operation.id(), SourceMerger.merge(current, operation.source())), log);
      return true;
    }
    if (operation.type() == Operation.Type.DELETE) {
      if (log) {
        translog.add(operation);
      }
      return deleteExisting(operation.id());
    }
    final byte[] encoded = ValueCodec.encode(operation.source());
    if (encoded.length > settings.maxDocumentBytes()) {
      throw new LeitaIndexException(
          "document ["
              + operation.id()
              + "] is larger than "
              + settings.maxDocumentBytes()
              + " bytes");
    }
    // The canonical form is what stored fields return: every integer a long, every float a double.
    final Map<String, Object> source =
        ValueCodec.decodeDocument(new ByteReader(MemorySegment.ofArray(encoded), 0));
    final DocumentParser.Result parsed = DocumentParser.parse(operation.id(), source, mapping);
    if (log) {
      translog.add(Operation.index(operation.id(), source));
    }
    mapping = parsed.mapping();
    final boolean existed = deleteExisting(operation.id());
    buffer.addDocument(parsed.document());
    return existed;
  }

  private static void validateId(final String id) {
    if (id == null || id.isEmpty()) {
      throw new LeitaIndexException("document id must not be empty");
    }
    if (id.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_ID_BYTES) {
      throw new LeitaIndexException("document id is longer than " + MAX_ID_BYTES + " bytes");
    }
  }

  private boolean deleteExisting(final String id) {
    boolean found = buffer.delete(id);
    for (final Entry entry : segments) {
      final int doc = SegmentReaders.lookupLiveId(entry.segment.reader(entry.live), id);
      if (doc >= 0) {
        entry.live.delete(doc);
        entry.dirtyOnDisk = true;
        deletesSincePublish = true;
        found = true;
      }
    }
    return found;
  }

  /** The current source of a document, visible immediately, or null. */
  public Map<String, Object> get(final String id) {
    lock.lock();
    try {
      ensureOpen();
      return currentSource(id);
    } finally {
      lock.unlock();
    }
  }

  private Map<String, Object> currentSource(final String id) {
    final Map<String, Object> buffered = buffer.sourceOf(id);
    if (buffered != null) {
      return buffered;
    }
    for (final Entry entry : segments) {
      final SegmentReader reader = entry.segment.reader(entry.live);
      final int doc = SegmentReaders.lookupLiveId(reader, id);
      if (doc >= 0) {
        return reader.source(doc);
      }
    }
    return null;
  }

  private void ensureOpen() {
    if (closed) {
      throw new LeitaIndexException("index writer is closed");
    }
  }

  // ---- refresh and flush

  public Mapping mapping() {
    lock.lock();
    try {
      return mapping;
    } finally {
      lock.unlock();
    }
  }

  /** Makes buffered writes and deletions visible to new searches. */
  public void refresh() {
    lock.lock();
    try {
      ensureOpen();
      refreshLocked();
    } finally {
      lock.unlock();
    }
    maybeMerge();
  }

  private void refreshLocked() {
    boolean changed = deletesSincePublish || snapshot == null;
    if (!buffer.isEmpty()) {
      if (buffer.numDocs() > 0) {
        final String name = nextSegmentName();
        final SegmentInfo info =
            SegmentWriter.write(dir, name, List.of(buffer.reader(name)), false);
        if (info != null) {
          unsynced.add(name);
          segments.add(new Entry(openSegment(name, false), new MutableLiveDocs(info.maxDoc()), 0));
        }
      }
      buffer = new MemoryIndex();
      changed = true;
    }
    if (changed) {
      publishSnapshot();
    }
  }

  private String nextSegmentName() {
    return "s" + nextSegmentNumber++;
  }

  private void publishSnapshot() {
    final List<SegmentReader> readers = new ArrayList<>();
    final List<DiskSegment> held = new ArrayList<>();
    for (final Entry entry : segments) {
      readers.add(entry.segment.reader(entry.live.snapshot()));
      held.add(entry.segment);
    }
    final Snapshot previous = snapshot;
    snapshot = new Snapshot(readers, held, mapping, ++snapshotVersion);
    deletesSincePublish = false;
    if (previous != null) {
      previous.decRef();
    }
  }

  /** Searches run against the snapshot; call {@link Snapshot#close()} when done. */
  public Snapshot acquireSnapshot() {
    while (true) {
      final Snapshot current = snapshot;
      if (current == null) {
        throw new LeitaIndexException("index is not open");
      }
      if (current.tryIncRef()) {
        return current;
      }
    }
  }

  /** Refreshes, then makes everything durable in segment files and starts a fresh translog. */
  public void flush() {
    lock.lock();
    try {
      ensureOpen();
      refreshLocked();
      for (final Entry entry : segments) {
        if (unsynced.contains(entry.segment.name())) {
          syncSegmentFiles(entry.segment.name());
        }
      }
      unsynced.clear();
      for (final Entry entry : segments) {
        if (entry.dirtyOnDisk) {
          entry.deletionGeneration++;
          LiveDocsFormat.write(
              dir.resolve(liveFileName(entry.segment.name(), entry.deletionGeneration)),
              entry.segment.maxDoc(),
              entry.live.words());
          entry.dirtyOnDisk = false;
        }
      }
      final long translogGeneration = translog.roll();
      writeCommit(translogGeneration);
      translog.trimBefore(translogGeneration);
      cleanup();
    } finally {
      lock.unlock();
    }
    maybeMerge();
  }

  private void writeCommit() {
    writeCommit(translog.generation());
  }

  private void writeCommit(final long translogGeneration) {
    final List<CommitPoint.SegmentCommit> committed = new ArrayList<>();
    for (final Entry entry : segments) {
      committed.add(
          new CommitPoint.SegmentCommit(
              entry.segment.name(), entry.deletionGeneration, entry.segment.maxDoc()));
    }
    final long generation = lastCommit == null ? 1 : lastCommit.generation() + 1;
    final CommitPoint commit =
        new CommitPoint(generation, translogGeneration, nextSegmentNumber, mapping, committed);
    CommitFormat.write(dir, commit);
    lastCommit = commit;
  }

  private void syncSegmentFiles(final String name) {
    for (final String extension : SegmentInfo.EXTENSIONS) {
      final Path file = dir.resolve(SegmentInfo.fileName(name, extension));
      try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
        channel.force(true);
      } catch (final IOException e) {
        throw new UncheckedIOException("cannot sync " + file, e);
      }
    }
  }

  private static String liveFileName(final String segment, final long generation) {
    return segment + "." + generation + ".liv";
  }

  // ---- merging

  private void maybeMerge() {
    if (closed) {
      return;
    }
    final MergeTask task;
    lock.lock();
    try {
      final List<TieredMergePolicy.Candidate> candidates = new ArrayList<>();
      for (final Entry entry : segments) {
        if (!entry.merging) {
          candidates.add(
              new TieredMergePolicy.Candidate(
                  entry.segment.name(), entry.live.liveCount(), entry.segment.maxDoc()));
        }
      }
      final List<String> picked =
          TieredMergePolicy.select(
              candidates, settings.mergeFactor(), settings.maxMergedSegmentDocs());
      if (picked.isEmpty()) {
        return;
      }
      task = prepareMerge(entry -> picked.contains(entry.segment.name()));
    } finally {
      lock.unlock();
    }
    if (task != null) {
      mergeExecutor.execute(task::runQuietly);
    }
  }

  /** Marks the chosen free segments as merging and captures what the merge will read. */
  private MergeTask prepareMerge(final java.util.function.Predicate<Entry> chooser) {
    final List<Entry> chosen = new ArrayList<>();
    for (final Entry entry : segments) {
      if (!entry.merging && chooser.test(entry)) {
        chosen.add(entry);
      }
    }
    if (chosen.isEmpty()) {
      return null;
    }
    final List<SegmentReader> readers = new ArrayList<>();
    final List<LiveDocs> startLive = new ArrayList<>();
    for (final Entry entry : chosen) {
      entry.merging = true;
      entry.segment.incRef();
      final LiveDocs live = entry.live.snapshot();
      startLive.add(live);
      readers.add(entry.segment.reader(live));
    }
    runningMerges++;
    final String mergedName = nextSegmentName();
    inProgress.add(mergedName);
    return new MergeTask(chosen, readers, startLive, mergedName);
  }

  private final class MergeTask {
    private final List<Entry> sources;
    private final List<SegmentReader> readers;
    private final List<LiveDocs> startLive;
    private final String name;

    MergeTask(
        final List<Entry> sources,
        final List<SegmentReader> readers,
        final List<LiveDocs> startLive,
        final String name) {
      this.sources = sources;
      this.readers = readers;
      this.startLive = startLive;
      this.name = name;
    }

    void runQuietly() {
      try {
        run();
      } catch (final RuntimeException e) {
        if (!closed) {
          LOG.error("merge into {} failed", name, e);
        }
      }
    }

    void run() {
      DiskSegment merged = null;
      try {
        if (!closed) {
          final SegmentInfo info = SegmentWriter.write(dir, name, readers, false);
          if (info != null) {
            unsyncedAdd(name);
            merged = openSegment(name, false);
          }
          final DiskSegment toInstall = merged;
          merged = null;
          install(info, toInstall);
        }
      } finally {
        if (merged != null) {
          merged.decRef();
        }
        lock.lock();
        try {
          for (final Entry source : sources) {
            source.merging = false;
            source.segment.decRef();
          }
          runningMerges--;
          inProgress.remove(name);
          mergesChanged.signalAll();
        } finally {
          lock.unlock();
        }
      }
      if (!closed) {
        maybeMerge();
      }
    }

    private void install(final SegmentInfo info, final DiskSegment merged) {
      lock.lock();
      try {
        if (closed) {
          if (merged != null) {
            merged.decRef();
          }
          return;
        }
        final int at = segments.indexOf(sources.get(0));
        MutableLiveDocs mergedLive = null;
        if (merged != null) {
          mergedLive = new MutableLiveDocs(info.maxDoc());
          carryOverDeletions(mergedLive);
        }
        segments.removeAll(sources);
        if (merged != null) {
          final Entry entry = new Entry(merged, mergedLive, 0);
          entry.dirtyOnDisk = mergedLive.liveCount() != info.maxDoc();
          segments.add(Math.min(at, segments.size()), entry);
        }
        // release the writer's own reference; the merge's temporary one is released in run()
        for (final Entry source : sources) {
          source.segment.decRef();
        }
        deletesSincePublish = true;
        publishSnapshot();
      } finally {
        lock.unlock();
      }
    }

    // Documents deleted from a source while the merge ran are deleted in the merged segment too.
    private void carryOverDeletions(final MutableLiveDocs mergedLive) {
      int newDoc = 0;
      for (int i = 0; i < sources.size(); i++) {
        final LiveDocs atStart = startLive.get(i);
        final MutableLiveDocs now = sources.get(i).live;
        for (int doc = 0; doc < atStart.maxDoc(); doc++) {
          if (atStart.isLive(doc)) {
            if (!now.isLive(doc)) {
              mergedLive.delete(newDoc);
            }
            newDoc++;
          }
        }
      }
    }
  }

  private void unsyncedAdd(final String name) {
    lock.lock();
    try {
      unsynced.add(name);
    } finally {
      lock.unlock();
    }
  }

  /** Merges until at most the given number of segments remain, waiting for background merges. */
  public void forceMerge(final int maxSegments) {
    if (maxSegments < 1) {
      throw new LeitaIndexException("maxSegments must be at least 1");
    }
    lock.lock();
    try {
      ensureOpen();
      refreshLocked();
      while (true) {
        if (segments.size() <= maxSegments) {
          return;
        }
        final long free = segments.stream().filter(e -> !e.merging).count();
        if (free >= 2) {
          final MergeTask task = prepareMerge(entry -> true);
          lock.unlock();
          try {
            task.run();
          } finally {
            lock.lock();
          }
        } else if (runningMerges > 0) {
          mergesChanged.awaitUninterruptibly();
        } else {
          return;
        }
      }
    } finally {
      lock.unlock();
    }
  }

  // ---- housekeeping

  private void scheduleCleanup() {
    if (closed) {
      return;
    }
    try {
      cleanupExecutor.execute(
          () -> {
            lock.lock();
            try {
              cleanup();
            } finally {
              lock.unlock();
            }
          });
    } catch (final java.util.concurrent.RejectedExecutionException ignored) {
      // shutting down
    }
  }

  /** Deletes files no commit and no open segment refers to: merged-away and orphaned ones. */
  private void cleanup() {
    final CommitPoint commit = lastCommit;
    final Set<String> keep = new HashSet<>(openSegments.keySet());
    keep.addAll(inProgress);
    final Map<String, Long> liveGenerations = new java.util.HashMap<>();
    if (commit != null) {
      for (final CommitPoint.SegmentCommit sc : commit.segments()) {
        keep.add(sc.name());
        liveGenerations.put(sc.name(), sc.deletionGeneration());
      }
    }
    for (final Entry entry : segments) {
      keep.add(entry.segment.name());
    }
    try (Stream<Path> files = Files.list(dir)) {
      for (final Path file : (Iterable<Path>) files::iterator) {
        final String name = file.getFileName().toString();
        if (shouldDelete(name, keep, liveGenerations, commit)) {
          try {
            Files.deleteIfExists(file);
          } catch (final IOException e) {
            LOG.debug("cannot delete {} yet", file, e);
          }
        }
      }
    } catch (final IOException e) {
      LOG.warn("cannot list {} for cleanup", dir, e);
    }
  }

  private static boolean shouldDelete(
      final String name,
      final Set<String> keep,
      final Map<String, Long> liveGenerations,
      final CommitPoint commit) {
    final Matcher segment = SEGMENT_FILE.matcher(name);
    if (segment.matches()) {
      return !keep.contains(segment.group(1));
    }
    final Matcher live = LIVE_FILE.matcher(name);
    if (live.matches()) {
      final Long current = liveGenerations.get(live.group(1));
      return current == null || current != Long.parseLong(live.group(2));
    }
    final Matcher commitFile = COMMIT_FILE.matcher(name);
    if (commitFile.matches()) {
      return commit != null
          && (commitFile.group(2) != null
              || Long.parseLong(commitFile.group(1)) != commit.generation());
    }
    return false;
  }

  public Stats stats() {
    lock.lock();
    try {
      long live = 0;
      long deleted = 0;
      long bytes = 0;
      for (final Entry entry : segments) {
        live += entry.live.liveCount();
        deleted += entry.segment.maxDoc() - entry.live.liveCount();
        for (final String extension : SegmentInfo.EXTENSIONS) {
          try {
            bytes += Files.size(dir.resolve(SegmentInfo.fileName(entry.segment.name(), extension)));
          } catch (final IOException ignored) {
            // file being replaced, size is approximate
          }
        }
      }
      return new Stats(
          segments.size(),
          live,
          deleted,
          buffer.numDocs(),
          bytes,
          lastCommit == null ? 0 : lastCommit.generation(),
          translog == null ? 0 : translog.generation());
    } finally {
      lock.unlock();
    }
  }

  public Path directory() {
    return dir;
  }

  @Override
  public void close() {
    lock.lock();
    try {
      if (closed) {
        return;
      }
      flush();
      closed = true;
      mergesChanged.signalAll();
    } finally {
      lock.unlock();
    }
    if (refresher != null) {
      refresher.shutdownNow();
    }
    mergeExecutor.shutdown();
    cleanupExecutor.shutdown();
    try {
      mergeExecutor.awaitTermination(60, TimeUnit.SECONDS);
      cleanupExecutor.awaitTermination(10, TimeUnit.SECONDS);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    lock.lock();
    try {
      translog.close();
      snapshot.decRef();
      for (final Entry entry : segments) {
        entry.segment.decRef();
      }
      segments.clear();
    } finally {
      lock.unlock();
    }
    releaseLock();
  }
}
