package dev.leita.engine;

import dev.leita.core.LeitaNotFoundException;
import dev.leita.core.Mapping;
import dev.leita.index.IndexWriter;
import dev.leita.index.Operation;
import dev.leita.index.Snapshot;
import dev.leita.search.SearchRequest;
import dev.leita.search.SearchRequestParser;
import dev.leita.search.SearchResponse;
import dev.leita.search.exec.IndexSearcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;

/** One index: document operations, search, and the operational commands. */
public final class LeitaIndex implements AutoCloseable {

  private final String name;
  private final IndexWriter writer;
  private final ExecutorService searchPool;

  LeitaIndex(final String name, final IndexWriter writer, final ExecutorService searchPool) {
    this.name = name;
    this.writer = writer;
    this.searchPool = searchPool;
  }

  public String name() {
    return name;
  }

  public Mapping mapping() {
    return writer.mapping();
  }

  /** Indexes the document, replacing any previous version; a null id is generated. */
  public BulkResult index(final String id, final Map<String, Object> source) {
    return single(BulkAction.index(id, source));
  }

  public BulkResult update(final String id, final Map<String, Object> partial) {
    return single(BulkAction.update(id, partial));
  }

  public BulkResult delete(final String id) {
    return single(BulkAction.delete(id));
  }

  private BulkResult single(final BulkAction action) {
    final BulkResult result = bulk(List.of(action)).get(0);
    if (result.failed()) {
      throw result.error();
    }
    return result;
  }

  /** Applies the actions in order and makes them durable together; failures are per item. */
  public List<BulkResult> bulk(final List<BulkAction> actions) {
    final List<Operation> operations = new ArrayList<>();
    final List<String> ids = new ArrayList<>();
    for (final BulkAction action : actions) {
      final String id =
          action.id() == null && action.type() == BulkAction.Type.INDEX
              ? UUID.randomUUID().toString()
              : action.id();
      ids.add(id);
      operations.add(
          switch (action.type()) {
            case INDEX -> Operation.index(id, action.source());
            case UPDATE -> Operation.update(id, action.source());
            case DELETE -> Operation.delete(id);
          });
    }
    final List<IndexWriter.WriteResult> written = writer.bulk(operations);
    final List<BulkResult> results = new ArrayList<>();
    for (int i = 0; i < actions.size(); i++) {
      results.add(toResult(actions.get(i).type(), ids.get(i), written.get(i)));
    }
    return results;
  }

  private static BulkResult toResult(
      final BulkAction.Type type, final String id, final IndexWriter.WriteResult written) {
    if (written.failed()) {
      return new BulkResult(id, BulkResult.Outcome.FAILED, written.error());
    }
    return switch (type) {
      case INDEX ->
          new BulkResult(
              id,
              written.existed() ? BulkResult.Outcome.UPDATED : BulkResult.Outcome.CREATED,
              null);
      case UPDATE -> new BulkResult(id, BulkResult.Outcome.UPDATED, null);
      case DELETE ->
          new BulkResult(
              id,
              written.existed() ? BulkResult.Outcome.DELETED : BulkResult.Outcome.NOT_FOUND,
              null);
    };
  }

  /** The current document, visible even before the next refresh. */
  public Map<String, Object> get(final String id) {
    final Map<String, Object> source = writer.get(id);
    if (source == null) {
      throw new LeitaNotFoundException("document [" + id + "] not found in index [" + name + "]");
    }
    return source;
  }

  public SearchResponse search(final SearchRequest request) {
    try (Snapshot snapshot = writer.acquireSnapshot()) {
      return new IndexSearcher(snapshot.readers(), snapshot.mapping(), searchPool).search(request);
    }
  }

  /** Searches with a request body in the JSON query language, already decoded into maps. */
  public SearchResponse search(final Map<String, Object> body) {
    return search(SearchRequestParser.parse(body));
  }

  public void refresh() {
    writer.refresh();
  }

  public void flush() {
    writer.flush();
  }

  public void forceMerge(final int maxSegments) {
    writer.forceMerge(maxSegments);
  }

  public IndexStats stats() {
    final IndexWriter.Stats stats = writer.stats();
    return new IndexStats(
        name,
        stats.liveDocs() + stats.bufferedDocs(),
        stats.deletedDocs(),
        stats.bufferedDocs(),
        stats.segments(),
        stats.sizeBytes(),
        stats.commitGeneration());
  }

  @Override
  public void close() {
    writer.close();
  }
}
