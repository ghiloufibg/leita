package dev.leita.bench;

import dev.leita.search.SearchRequest;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.lucene.search.ScoreDoc;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/** Latency of the same query on a single merged segment, Leita against Lucene. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class QueryLatencyBenchmark {

  @Param({
    "term-frequent",
    "term-medium",
    "term-rare",
    "or-two-medium",
    "and-frequent-medium",
    "or-three-top100",
    "phrase",
    "bool-filter",
    "prefix",
    "fuzzy"
  })
  public String query;

  @Param({"leita", "lucene"})
  public String engine;

  private BenchIndexes indexes;
  private SearchRequest leitaRequest;
  private org.apache.lucene.search.Query luceneQuery;
  private int size;

  @Setup
  public void setup() throws IOException {
    indexes = BenchIndexes.open(BenchIndexes.corpus());
    final Map<String, Workload.Named> workload = Workload.build(indexes.documents);
    final Workload.Named named = workload.get(query);
    size = named.size();
    leitaRequest =
        new SearchRequest(named.query(), 0, size, java.util.List.of(), Map.of(), null, false);
    luceneQuery = LuceneSupport.translate(named.query());
  }

  @TearDown
  public void tearDown() throws IOException {
    indexes.close();
  }

  @Benchmark
  public long search() throws IOException {
    if (engine.equals("leita")) {
      return indexes.leita.search(leitaRequest).totalHits();
    }
    final var top = indexes.lucene.search(luceneQuery, size);
    long checksum = top.totalHits.value();
    for (final ScoreDoc hit : top.scoreDocs) {
      checksum += indexes.lucene.storedFields().document(hit.doc).get("_id").length();
    }
    return checksum;
  }
}
