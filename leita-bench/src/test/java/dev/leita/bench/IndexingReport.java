package dev.leita.bench;

import dev.leita.analysis.AnalyzerRegistry;
import dev.leita.core.IndexSettings;
import dev.leita.engine.BulkAction;
import dev.leita.engine.LeitaEngine;
import dev.leita.engine.LeitaIndex;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.store.FSDirectory;

/** Indexing throughput and index size for both engines, with the same tokens fed to both. */
final class IndexingReport {

  record Result(
      String engine,
      long indexMillis,
      long sizeBytes,
      long mergeMillis,
      long mergedSizeBytes,
      long documents,
      double megabytes) {

    double docsPerSecond() {
      return documents * 1000.0 / indexMillis;
    }

    double megabytesPerSecond() {
      return megabytes * 1000.0 / indexMillis;
    }
  }

  record Report(List<Result> results, long analysisMillis, double megabytes, long tokens) {}

  private IndexingReport() {}

  static Report run(final List<BenchDoc> docs, final Path scratch) throws IOException {
    BenchIndexes.deleteRecursively(scratch);
    Files.createDirectories(scratch);
    final List<BenchDoc> warmup = docs.subList(0, Math.min(docs.size(), 20_000));
    leita(warmup, scratch.resolve("warm-leita"));
    lucene(warmup, scratch.resolve("warm-lucene"));
    final Result leita = leita(docs, scratch.resolve("leita"));
    final Result lucene = lucene(docs, scratch.resolve("lucene"));

    long tokens = 0;
    final long started = System.nanoTime();
    for (final BenchDoc doc : docs) {
      tokens += AnalyzerRegistry.get("english").analyze(doc.title()).size();
      tokens += AnalyzerRegistry.get("english").analyze(doc.body()).size();
    }
    final long analysisMillis = (System.nanoTime() - started) / 1_000_000;
    return new Report(List.of(leita, lucene), analysisMillis, megabytes(docs), tokens);
  }

  private static double megabytes(final List<BenchDoc> docs) {
    long chars = 0;
    for (final BenchDoc doc : docs) {
      chars += doc.title().length() + doc.body().length();
    }
    return chars / (1024.0 * 1024.0);
  }

  private static Result leita(final List<BenchDoc> docs, final Path directory) throws IOException {
    try (LeitaEngine engine = LeitaEngine.open(directory, IndexSettings.defaults())) {
      final LeitaIndex index = engine.createIndex("docs", Corpus.mapping());
      final long started = System.nanoTime();
      final List<BulkAction> batch = new ArrayList<>();
      for (final BenchDoc doc : docs) {
        batch.add(BulkAction.index(doc.id(), doc.source()));
        if (batch.size() == 1000) {
          index.bulk(batch);
          batch.clear();
        }
      }
      index.bulk(batch);
      index.refresh();
      index.flush();
      final long indexMillis = (System.nanoTime() - started) / 1_000_000;
      final long size = BenchIndexes.sizeOf(directory);
      final long mergeStarted = System.nanoTime();
      index.forceMerge(1);
      index.flush();
      final long mergeMillis = (System.nanoTime() - mergeStarted) / 1_000_000;
      return new Result(
          "leita",
          indexMillis,
          size,
          mergeMillis,
          BenchIndexes.sizeOf(directory),
          docs.size(),
          megabytes(docs));
    }
  }

  private static Result lucene(final List<BenchDoc> docs, final Path directory) throws IOException {
    try (IndexWriter writer =
        new IndexWriter(FSDirectory.open(directory), LuceneSupport.config())) {
      final long started = System.nanoTime();
      for (final BenchDoc doc : docs) {
        writer.addDocument(LuceneSupport.document(doc));
      }
      writer.commit();
      final long indexMillis = (System.nanoTime() - started) / 1_000_000;
      final long size = BenchIndexes.sizeOf(directory);
      final long mergeStarted = System.nanoTime();
      writer.forceMerge(1);
      writer.commit();
      final long mergeMillis = (System.nanoTime() - mergeStarted) / 1_000_000;
      return new Result(
          "lucene",
          indexMillis,
          size,
          mergeMillis,
          BenchIndexes.sizeOf(directory),
          docs.size(),
          megabytes(docs));
    }
  }
}
