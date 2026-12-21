package dev.leita.search.reference;

import dev.leita.core.Mapping;
import dev.leita.search.SearchRequest;
import dev.leita.search.SearchResponse;
import java.util.List;
import java.util.Random;
import java.util.function.Function;

/** Runs random requests against an engine and the oracle and fails on the first difference. */
public final class DifferentialHarness {

  private DifferentialHarness() {}

  /**
   * How many of the compared requests actually returned something, to prove the check has teeth.
   */
  public record Summary(int requests, int withHits, int withAggregations, int withFieldSort) {}

  public static Summary run(
      final Mapping mapping,
      final List<BruteForceSearcher.Doc> liveDocs,
      final Function<SearchRequest, SearchResponse> engine,
      final long seed,
      final int requests) {
    final BruteForceSearcher oracle = new BruteForceSearcher(mapping, liveDocs);
    final RandomQueries generator = new RandomQueries(new Random(seed), mapping, liveDocs);
    int withHits = 0;
    int withAggregations = 0;
    int withFieldSort = 0;
    for (int i = 0; i < requests; i++) {
      final SearchRequest request = generator.nextRequest();
      final String context = "seed " + seed + " request #" + i + " " + request;
      final SearchResponse expected = oracle.search(request);
      ResultComparator.assertSame(expected, engine.apply(request), context);
      withHits += expected.hits().isEmpty() ? 0 : 1;
      withAggregations += expected.aggregations().isEmpty() ? 0 : 1;
      withFieldSort += request.sort().isEmpty() || request.sort().get(0).isScore() ? 0 : 1;
    }
    final Summary summary = new Summary(requests, withHits, withAggregations, withFieldSort);
    if (withHits < requests / 3) {
      throw new AssertionError(
          "too few requests returned hits, the comparison proves little: " + summary);
    }
    return summary;
  }
}
