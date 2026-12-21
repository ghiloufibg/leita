package dev.leita.bench;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Real English text: public-domain novels from Project Gutenberg, one document per paragraph. */
public final class GutenbergCorpus implements Corpus {

  private static final int[] BOOKS = {
    1342, 84, 11, 1661, 98, 345, 2701, 1260, 74, 1400, 174, 76, 2591, 120, 1952, 205, 64317, 2554
  };

  private final Path cache;

  public GutenbergCorpus(final Path cache) {
    this.cache = cache;
  }

  @Override
  public String name() {
    return "gutenberg";
  }

  /** Downloads each book once into the cache; books that cannot be fetched are skipped. */
  @Override
  public List<BenchDoc> documents() {
    final List<BenchDoc> docs = new ArrayList<>();
    try {
      Files.createDirectories(cache);
    } catch (final IOException e) {
      throw new IllegalStateException("cannot create " + cache, e);
    }
    for (final int book : BOOKS) {
      final Path file = cache.resolve("pg" + book + ".txt");
      try {
        if (!Files.exists(file)) {
          download(book, file);
        }
        docs.addAll(paragraphs("book" + book, Files.readString(file, StandardCharsets.UTF_8)));
      } catch (final IOException | InterruptedException e) {
        if (e instanceof InterruptedException) {
          Thread.currentThread().interrupt();
        }
        System.err.println("skipping book " + book + ": " + e.getMessage());
      }
    }
    if (docs.isEmpty()) {
      throw new IllegalStateException("no Gutenberg book could be downloaded into " + cache);
    }
    return docs;
  }

  private static void download(final int book, final Path target)
      throws IOException, InterruptedException {
    final HttpClient client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    final HttpRequest request =
        HttpRequest.newBuilder(
                URI.create("https://www.gutenberg.org/cache/epub/" + book + "/pg" + book + ".txt"))
            .timeout(Duration.ofSeconds(90))
            .build();
    final HttpResponse<String> response =
        client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    if (response.statusCode() != 200 || response.body().length() < 10_000) {
      throw new IOException("HTTP " + response.statusCode());
    }
    Files.writeString(target, response.body(), StandardCharsets.UTF_8);
  }

  static List<BenchDoc> paragraphs(final String book, final String text) {
    final int start = Math.max(text.indexOf("*** START"), 0);
    final int end = text.indexOf("*** END") > 0 ? text.indexOf("*** END") : text.length();
    final List<BenchDoc> docs = new ArrayList<>();
    int n = 0;
    for (final String paragraph : text.substring(start, end).replace("\r", "").split("\n\\s*\n")) {
      final String clean = paragraph.replaceAll("\\s+", " ").trim();
      if (clean.length() < 40) {
        continue;
      }
      final String[] words = clean.split(" ");
      docs.add(
          new BenchDoc(
              book + "-" + n++,
              String.join(" ", java.util.Arrays.copyOf(words, Math.min(words.length, 7))),
              clean,
              book));
    }
    return docs;
  }
}
