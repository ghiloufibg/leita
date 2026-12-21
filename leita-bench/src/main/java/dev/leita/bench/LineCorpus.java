package dev.leita.bench;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Loads a text file with one document per line, as {@code title<TAB>text}. This is how a Wikipedia
 * abstracts dump (for example DBpedia's long abstracts) is fed to the benchmarks.
 */
public final class LineCorpus implements Corpus {

  private final Path file;
  private final int limit;

  public LineCorpus(final Path file, final int limit) {
    this.file = file;
    this.limit = limit;
  }

  @Override
  public String name() {
    return file.getFileName().toString();
  }

  @Override
  public List<BenchDoc> documents() {
    final List<BenchDoc> docs = new ArrayList<>();
    try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      String line;
      while ((line = reader.readLine()) != null && docs.size() < limit) {
        final int tab = line.indexOf('\t');
        if (tab <= 0 || tab == line.length() - 1) {
          continue;
        }
        docs.add(
            new BenchDoc(
                "line-" + docs.size(),
                line.substring(0, tab),
                line.substring(tab + 1),
                "c" + (docs.size() % 10)));
      }
    } catch (final IOException e) {
      throw new IllegalStateException("cannot read " + file, e);
    }
    return docs;
  }
}
