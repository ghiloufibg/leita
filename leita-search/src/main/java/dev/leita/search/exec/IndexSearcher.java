package dev.leita.search.exec;

import dev.leita.codec.PostingsEnum;
import dev.leita.codec.TermsEnum;
import dev.leita.core.FieldMapping;
import dev.leita.core.LeitaIndexException;
import dev.leita.core.LeitaQueryException;
import dev.leita.core.Mapping;
import dev.leita.index.FieldReader;
import dev.leita.index.LiveDocs;
import dev.leita.index.SegmentReader;
import dev.leita.search.SearchRequest;
import dev.leita.search.SearchResponse;
import dev.leita.search.SortSpec;
import dev.leita.search.agg.Aggregation;
import dev.leita.search.agg.AggregationResult;
import dev.leita.search.agg.Aggregations;
import dev.leita.search.highlight.Highlighter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Searches a fixed set of segments; statistics are computed over live documents only. */
public final class IndexSearcher {

  public record FieldStats(long docCount, long sumLength) {}

  private final List<SegmentReader> segments;
  private final Mapping mapping;
  private final ExecutorService executor;
  private final Map<String, FieldStats> statsCache = new ConcurrentHashMap<>();

  /** Segments are searched in parallel on the executor, or one after the other when it is null. */
  public IndexSearcher(
      final List<SegmentReader> segments, final Mapping mapping, final ExecutorService executor) {
    this.segments = List.copyOf(segments);
    this.mapping = mapping;
    this.executor = executor;
  }

  public IndexSearcher(final List<SegmentReader> segments, final Mapping mapping) {
    this(segments, mapping, null);
  }

  public Mapping mapping() {
    return mapping;
  }

  public List<SegmentReader> segments() {
    return segments;
  }

  public int numDocs() {
    int total = 0;
    for (final SegmentReader segment : segments) {
      total += segment.numDocs();
    }
    return total;
  }

  public FieldStats fieldStats(final String field) {
    return statsCache.computeIfAbsent(field, this::computeStats);
  }

  private FieldStats computeStats(final String field) {
    long docCount = 0;
    long sumLength = 0;
    for (final SegmentReader segment : segments) {
      final FieldReader reader = segment.field(field);
      if (reader == null) {
        continue;
      }
      final LiveDocs live = segment.liveDocs();
      if (!live.hasDeletes()) {
        docCount += reader.docCount();
        sumLength += reader.sumLength();
        continue;
      }
      for (int doc = 0; doc < segment.maxDoc(); doc++) {
        if (!live.isLive(doc)) {
          continue;
        }
        switch (reader.mapping().type()) {
          case TEXT -> {
            final int length = reader.norms().length(doc);
            if (length > 0) {
              docCount++;
              sumLength += length;
            }
          }
          case KEYWORD -> docCount += reader.sortedValues().count(doc) > 0 ? 1 : 0;
          default -> docCount += reader.numericValues().count(doc) > 0 ? 1 : 0;
        }
      }
    }
    return new FieldStats(docCount, sumLength);
  }

  public long docFreq(final String field, final String term) {
    long total = 0;
    for (final SegmentReader segment : segments) {
      final FieldReader reader = segment.field(field);
      if (reader == null || reader.terms() == null) {
        continue;
      }
      final TermsEnum terms = reader.terms().iterator();
      if (!terms.seekExact(term)) {
        continue;
      }
      final LiveDocs live = segment.liveDocs();
      if (!live.hasDeletes()) {
        total += terms.docFreq();
        continue;
      }
      final PostingsEnum postings = terms.postings(false);
      for (int doc = postings.nextDoc();
          doc != PostingsEnum.NO_MORE_DOCS;
          doc = postings.nextDoc()) {
        if (live.isLive(doc)) {
          total++;
        }
      }
    }
    return total;
  }

  public SearchResponse search(final SearchRequest request) {
    final long started = System.nanoTime();
    validatePaging(request);
    final Weight weight = QueryPlanner.plan(request.query(), this);
    final List<SortSpec> sortSpecs =
        request.sort().isEmpty() ? List.of(SortSpec.byScore()) : request.sort();
    final SortKeys sortKeys = SortKeys.resolve(sortSpecs, mapping);
    final Map<String, FieldMapping> aggregationFields = new LinkedHashMap<>();
    for (final Map.Entry<String, Aggregation> entry : request.aggregations().entrySet()) {
      aggregationFields.put(entry.getKey(), Aggregations.validate(entry.getValue(), mapping));
    }
    final int window = request.from() + request.size();

    final List<SegmentResult> results =
        searchSegments(request, weight, sortKeys, aggregationFields, window);

    long totalHits = 0;
    final List<ScoredDoc> candidates = new ArrayList<>();
    for (final SegmentResult result : results) {
      totalHits += result.total;
      candidates.addAll(result.top);
    }
    final Comparator<ScoredDoc> order = sortKeys.comparator();
    candidates.sort(order);
    final int end = Math.min(window, candidates.size());
    final List<SearchResponse.Hit> hits = new ArrayList<>();
    for (int i = Math.min(request.from(), end); i < end; i++) {
      hits.add(fetch(candidates.get(i), request, sortKeys));
    }

    final Map<String, AggregationResult> aggregations = new LinkedHashMap<>();
    for (final Map.Entry<String, Aggregation> entry : request.aggregations().entrySet()) {
      final List<Object> partials = new ArrayList<>();
      for (final SegmentResult result : results) {
        partials.add(result.partials.get(entry.getKey()));
      }
      aggregations.put(
          entry.getKey(),
          Aggregations.merge(entry.getValue(), aggregationFields.get(entry.getKey()), partials));
    }
    return new SearchResponse(
        totalHits, hits, aggregations, (System.nanoTime() - started) / 1_000_000);
  }

  private static void validatePaging(final SearchRequest request) {
    if (request.from() < 0 || request.size() < 0) {
      throw new LeitaQueryException("from and size must not be negative");
    }
    if ((long) request.from() + request.size() > SearchRequest.MAX_WINDOW) {
      throw new LeitaQueryException(
          "result window is too large, from + size must be at most " + SearchRequest.MAX_WINDOW);
    }
  }

  private List<SegmentResult> searchSegments(
      final SearchRequest request,
      final Weight weight,
      final SortKeys sortKeys,
      final Map<String, FieldMapping> aggregationFields,
      final int window) {
    final List<SegmentResult> results = new ArrayList<>();
    if (executor == null || segments.size() <= 1) {
      for (final SegmentReader segment : segments) {
        results.add(searchSegment(segment, request, weight, sortKeys, aggregationFields, window));
      }
      return results;
    }
    final List<Future<SegmentResult>> futures = new ArrayList<>();
    for (final SegmentReader segment : segments) {
      futures.add(
          executor.submit(
              () -> searchSegment(segment, request, weight, sortKeys, aggregationFields, window)));
    }
    try {
      for (final Future<SegmentResult> future : futures) {
        results.add(future.get());
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new LeitaIndexException("search interrupted", e);
    } catch (final ExecutionException e) {
      if (e.getCause() instanceof RuntimeException runtime) {
        throw runtime;
      }
      throw new LeitaIndexException("search failed", e.getCause());
    }
    return results;
  }

  private SegmentResult searchSegment(
      final SegmentReader segment,
      final SearchRequest request,
      final Weight weight,
      final SortKeys sortKeys,
      final Map<String, FieldMapping> aggregationFields,
      final int window) {
    final Map<String, Aggregations.Collector> collectors = new LinkedHashMap<>();
    for (final Map.Entry<String, Aggregation> entry : request.aggregations().entrySet()) {
      collectors.put(
          entry.getKey(),
          Aggregations.collector(entry.getValue(), aggregationFields.get(entry.getKey()), segment));
    }
    final SortKeys.SegmentKeys keys = sortKeys.forSegment(segment);
    final Comparator<ScoredDoc> order = sortKeys.comparator();
    final PriorityQueue<ScoredDoc> heap =
        new PriorityQueue<>(Math.max(window, 1) + 1, order.reversed());
    long total = 0;
    final Scorer scorer = weight.scorer(segment);
    if (scorer != null) {
      final LiveDocs live = segment.liveDocs();
      final boolean scoreOnly = sortKeys.isScoreOnly();
      for (int doc = scorer.nextDoc(); doc != Scorer.NO_MORE_DOCS; doc = scorer.nextDoc()) {
        if (!live.isLive(doc)) {
          continue;
        }
        total++;
        for (final Aggregations.Collector collector : collectors.values()) {
          collector.collect(doc);
        }
        if (window == 0) {
          continue;
        }
        final double score = sortKeys.needsScore() ? scorer.score() : Double.NaN;
        if (scoreOnly && heap.size() == window && score < heap.peek().score) {
          continue;
        }
        heap.offer(new ScoredDoc(segment, doc, score, keys.keys(doc, score)));
        if (heap.size() > window) {
          heap.poll();
        }
      }
    }
    final Map<String, Object> partials = new LinkedHashMap<>();
    collectors.forEach((name, collector) -> partials.put(name, collector.partial()));
    return new SegmentResult(total, new ArrayList<>(heap), partials);
  }

  private SearchResponse.Hit fetch(
      final ScoredDoc hit, final SearchRequest request, final SortKeys sortKeys) {
    Map<String, Object> source = null;
    Map<String, List<String>> highlight = Map.of();
    if (request.fetchSource() || request.highlight() != null) {
      source = hit.reader.source(hit.doc);
    }
    if (request.highlight() != null) {
      highlight = Highlighter.highlight(request.query(), mapping, source, request.highlight());
    }
    return new SearchResponse.Hit(
        hit.id(),
        hit.score,
        request.sort().isEmpty() ? List.of() : sortKeys.externalValues(hit.keys),
        request.fetchSource() ? source : null,
        highlight);
  }

  private static final class SegmentResult {
    final long total;
    final List<ScoredDoc> top;
    final Map<String, Object> partials;

    SegmentResult(final long total, final List<ScoredDoc> top, final Map<String, Object> partials) {
      this.total = total;
      this.top = top;
      this.partials = partials;
    }
  }
}
