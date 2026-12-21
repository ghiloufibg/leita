package dev.leita.bench;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Scales a real corpus up: documents are new word sequences sampled from the word frequencies of
 * the base corpus, so the vocabulary and the Zipf-shaped term distribution stay realistic while the
 * document count can reach hundreds of thousands. Phrases are not preserved.
 */
public final class ScaledCorpus implements Corpus {

  private final Corpus base;
  private final int documents;
  private final long seed;

  public ScaledCorpus(final Corpus base, final int documents, final long seed) {
    this.base = base;
    this.documents = documents;
    this.seed = seed;
  }

  @Override
  public String name() {
    return base.name() + "-" + documents;
  }

  @Override
  public List<BenchDoc> documents() {
    final List<BenchDoc> real = base.documents();
    if (documents <= real.size()) {
      return real.subList(0, documents);
    }
    final List<String> words = new ArrayList<>();
    final Map<String, List<String>> categories = new HashMap<>();
    for (final BenchDoc doc : real) {
      for (final String word : doc.body().split(" ")) {
        words.add(word);
      }
      categories.computeIfAbsent(doc.category(), k -> new ArrayList<>());
    }
    final List<String> categoryNames = new ArrayList<>(categories.keySet());
    categoryNames.sort(String::compareTo);
    final Random random = new Random(seed);
    final List<BenchDoc> docs = new ArrayList<>(real);
    while (docs.size() < documents) {
      final int length = 15 + random.nextInt(110);
      final StringBuilder body = new StringBuilder();
      for (int i = 0; i < length; i++) {
        if (i > 0) {
          body.append(' ');
        }
        body.append(words.get(random.nextInt(words.size())));
      }
      final String[] first = body.toString().split(" ", 8);
      docs.add(
          new BenchDoc(
              "gen-" + docs.size(),
              String.join(" ", java.util.Arrays.copyOf(first, Math.min(first.length, 7))),
              body.toString(),
              categoryNames.get(random.nextInt(categoryNames.size()))));
    }
    return docs;
  }
}
