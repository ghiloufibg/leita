package dev.leita.engine;

import dev.leita.search.reference.BruteForceSearcher;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A real English corpus: public-domain novels from Project Gutenberg, one document per paragraph.
 */
final class GutenbergCorpus {

  static final Map<String, Integer> BOOKS =
      Map.of(
          "pride", 1342,
          "frankenstein", 84,
          "alice", 11,
          "sherlock", 1661,
          "twocities", 98,
          "dracula", 345);

  private GutenbergCorpus() {}

  /** Downloads each book once into the cache directory; empty when the network is unavailable. */
  static Optional<List<BruteForceSearcher.Doc>> load(final Path cache) {
    try {
      Files.createDirectories(cache);
      final List<BruteForceSearcher.Doc> docs = new ArrayList<>();
      for (final Map.Entry<String, Integer> book : BOOKS.entrySet()) {
        final Path file = cache.resolve(book.getKey() + ".txt");
        if (!Files.exists(file)) {
          download(book.getValue(), file);
        }
        docs.addAll(paragraphs(book.getKey(), Files.readString(file, StandardCharsets.UTF_8)));
      }
      return Optional.of(docs);
    } catch (final IOException | InterruptedException e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      return Optional.empty();
    }
  }

  private static void download(final int id, final Path target)
      throws IOException, InterruptedException {
    final HttpClient client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    final HttpRequest request =
        HttpRequest.newBuilder(
                URI.create("https://www.gutenberg.org/cache/epub/" + id + "/pg" + id + ".txt"))
            .timeout(Duration.ofSeconds(60))
            .build();
    final HttpResponse<String> response =
        client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    if (response.statusCode() != 200 || response.body().length() < 10_000) {
      throw new IOException("cannot download book " + id + ": HTTP " + response.statusCode());
    }
    Files.writeString(target, response.body(), StandardCharsets.UTF_8);
  }

  static List<BruteForceSearcher.Doc> paragraphs(final String book, final String text) {
    final int start = Math.max(text.indexOf("*** START"), 0);
    final int end = text.indexOf("*** END") > 0 ? text.indexOf("*** END") : text.length();
    final List<BruteForceSearcher.Doc> docs = new ArrayList<>();
    int n = 0;
    for (final String paragraph : text.substring(start, end).replace("\r", "").split("\n\\s*\n")) {
      final String clean = paragraph.replaceAll("\\s+", " ").trim();
      if (clean.length() < 40) {
        continue;
      }
      final String[] words = clean.split(" ");
      final Map<String, Object> source = new LinkedHashMap<>();
      source.put(
          "title", String.join(" ", java.util.Arrays.copyOf(words, Math.min(words.length, 7))));
      source.put("body", clean);
      source.put("category", book);
      docs.add(new BruteForceSearcher.Doc(book + "-" + n++, source));
    }
    return docs;
  }
}
