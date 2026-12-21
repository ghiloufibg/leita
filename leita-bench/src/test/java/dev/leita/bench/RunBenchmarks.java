package dev.leita.bench;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/**
 * Runs the whole comparison and writes the results table. Settings come from system properties:
 * leita.bench.docs, leita.bench.corpus (a TSV file), leita.bench.dir, leita.bench.cache and
 * leita.bench.report (output file).
 */
public final class RunBenchmarks {

  private RunBenchmarks() {}

  public static void main(final String[] args) throws IOException, RunnerException {
    final Corpus corpus = BenchIndexes.corpus();
    final List<BenchDoc> docs = corpus.documents();
    System.out.println("corpus " + corpus.name() + ": " + docs.size() + " documents");

    final Path scratch =
        Path.of(System.getProperty("leita.bench.dir", "target/bench-data")).resolve("scratch");
    final IndexingReport.Report indexing = IndexingReport.run(docs, scratch);
    BenchIndexes.deleteRecursively(scratch);
    BenchIndexes.open(corpus).close();

    final Options options =
        new OptionsBuilder()
            .include(QueryLatencyBenchmark.class.getSimpleName())
            .jvmArgsAppend(jvmArguments())
            .build();
    final Collection<RunResult> results = new Runner(options).run();

    final String markdown = markdown(corpus, docs, indexing, results);
    System.out.println(markdown);
    final Path report = Path.of(System.getProperty("leita.bench.report", "target/benchmarks.md"));
    if (report.getParent() != null) {
      Files.createDirectories(report.getParent());
    }
    Files.writeString(report, markdown);
    System.out.println("written to " + report.toAbsolutePath());
  }

  private static String[] jvmArguments() {
    final List<String> arguments =
        new ArrayList<>(List.of("-Xmx3g", "--enable-native-access=ALL-UNNAMED"));
    for (final String property :
        List.of("leita.bench.docs", "leita.bench.corpus", "leita.bench.dir", "leita.bench.cache")) {
      if (System.getProperty(property) != null) {
        arguments.add("-D" + property + "=" + System.getProperty(property));
      }
    }
    return arguments.toArray(new String[0]);
  }

  private static String markdown(
      final Corpus corpus,
      final List<BenchDoc> docs,
      final IndexingReport.Report indexing,
      final Collection<RunResult> results) {
    final StringBuilder out = new StringBuilder();
    out.append("# Leita against Lucene\n\n");
    out.append(
        String.format(
            Locale.ROOT,
            "Corpus `%s`: %,d documents, %.1f MB of text (title and body), %,d tokens.%n"
                + "Machine: %d logical CPUs, %s, Java %s. Both engines index the same tokens produced by Leita's"
                + " english analyzer; Lucene 10.6 with BM25 (k1 1.2, b 0.75).%n%n",
            corpus.name(),
            docs.size(),
            indexing.megabytes(),
            indexing.tokens(),
            Runtime.getRuntime().availableProcessors(),
            System.getProperty("os.name"),
            System.getProperty("java.version")));

    out.append("## Indexing\n\n");
    out.append(
        "| Engine | Index time | Docs/s | MB/s | Size | Merge to 1 segment | Size after merge |\n");
    out.append("|---|---:|---:|---:|---:|---:|---:|\n");
    for (final IndexingReport.Result result : indexing.results()) {
      out.append(
          String.format(
              Locale.ROOT,
              "| %s | %.1f s | %,.0f | %.1f | %.1f MB | %.1f s | %.1f MB |%n",
              result.engine(),
              result.indexMillis() / 1000.0,
              result.docsPerSecond(),
              result.megabytesPerSecond(),
              result.sizeBytes() / 1048576.0,
              result.mergeMillis() / 1000.0,
              result.mergedSizeBytes() / 1048576.0));
    }
    out.append(
        String.format(
            Locale.ROOT,
            "%nLeita's analysis alone (tokenize, fold, stop, stem) takes %.1f s for the corpus, %,.0f tokens/s.%n"
                + "Lucene was fed the finished tokens, so that cost is Leita's alone in the first table.%n%n",
            indexing.analysisMillis() / 1000.0,
            indexing.tokens() * 1000.0 / indexing.analysisMillis()));

    out.append("## Query latency (microseconds per query, lower is better)\n\n");
    out.append("| Query | Leita | Lucene | Leita / Lucene |\n|---|---:|---:|---:|\n");
    final Map<String, double[]> table = new TreeMap<>();
    for (final RunResult result : results) {
      final String query = result.getParams().getParam("query");
      final boolean leita = result.getParams().getParam("engine").equals("leita");
      table.computeIfAbsent(query, k -> new double[2])[leita ? 0 : 1] =
          result.getPrimaryResult().getScore();
    }
    for (final String name : Workload.names()) {
      final double[] scores = table.get(name);
      if (scores != null) {
        out.append(
            String.format(
                Locale.ROOT,
                "| %s | %.1f | %.1f | %.1fx |%n",
                name,
                scores[0],
                scores[1],
                scores[0] / scores[1]));
      }
    }
    return out.toString();
  }
}
