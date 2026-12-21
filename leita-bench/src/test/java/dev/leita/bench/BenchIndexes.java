package dev.leita.bench;

import dev.leita.core.IndexSettings;
import dev.leita.engine.BulkAction;
import dev.leita.engine.LeitaEngine;
import dev.leita.engine.LeitaIndex;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.apache.lucene.search.IndexSearcher;

/** The two indexes the query benchmarks run against, built once and reused between runs. */
final class BenchIndexes implements AutoCloseable {

  final LeitaEngine engine;
  final LeitaIndex leita;
  final IndexSearcher lucene;
  final List<BenchDoc> documents;

  private BenchIndexes(
      final LeitaEngine engine,
      final LeitaIndex leita,
      final IndexSearcher lucene,
      final List<BenchDoc> documents) {
    this.engine = engine;
    this.leita = leita;
    this.lucene = lucene;
    this.documents = documents;
  }

  static Corpus corpus() {
    final int documents = Integer.getInteger("leita.bench.docs", 100_000);
    final Path cache = Path.of(System.getProperty("leita.bench.cache", "target/bench-cache"));
    final String file = System.getProperty("leita.bench.corpus");
    if (file != null) {
      return new LineCorpus(Path.of(file), documents);
    }
    return new ScaledCorpus(new GutenbergCorpus(cache), documents, 42);
  }

  static BenchIndexes open(final Corpus corpus) throws IOException {
    final Path root =
        Path.of(System.getProperty("leita.bench.dir", "target/bench-data")).resolve(corpus.name());
    final Path leitaDir = root.resolve("leita");
    final Path luceneDir = root.resolve("lucene");
    final List<BenchDoc> documents = corpus.documents();
    if (!Files.exists(root.resolve("ready"))) {
      deleteRecursively(root);
      Files.createDirectories(root);
      buildLeita(leitaDir, documents);
      LuceneSupport.build(luceneDir, documents);
      Files.writeString(root.resolve("ready"), Integer.toString(documents.size()));
    }
    final LeitaEngine engine =
        LeitaEngine.open(leitaDir, IndexSettings.defaults().withRefreshIntervalMillis(0));
    return new BenchIndexes(engine, engine.index("docs"), LuceneSupport.open(luceneDir), documents);
  }

  static void buildLeita(final Path directory, final List<BenchDoc> documents) {
    try (LeitaEngine engine = LeitaEngine.open(directory, IndexSettings.defaults())) {
      final LeitaIndex index = engine.createIndex("docs", Corpus.mapping());
      final List<BulkAction> batch = new ArrayList<>();
      for (final BenchDoc doc : documents) {
        batch.add(BulkAction.index(doc.id(), doc.source()));
        if (batch.size() == 1000) {
          index.bulk(batch);
          batch.clear();
        }
      }
      index.bulk(batch);
      index.refresh();
      index.forceMerge(1);
      index.flush();
    }
  }

  static void deleteRecursively(final Path directory) throws IOException {
    if (!Files.exists(directory)) {
      return;
    }
    try (Stream<Path> files = Files.walk(directory)) {
      for (final Path file : files.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(file);
      }
    }
  }

  static long sizeOf(final Path directory) throws IOException {
    try (Stream<Path> files = Files.walk(directory)) {
      long total = 0;
      for (final Path file : (Iterable<Path>) files::iterator) {
        if (Files.isRegularFile(file)) {
          total += Files.size(file);
        }
      }
      return total;
    }
  }

  @Override
  public void close() throws IOException {
    lucene.getIndexReader().close();
    engine.close();
  }
}
