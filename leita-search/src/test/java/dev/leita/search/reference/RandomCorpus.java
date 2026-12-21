package dev.leita.search.reference;

import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.Mapping;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Generates random documents over a small vocabulary so that queries have overlapping hits. */
public final class RandomCorpus {

  public static final List<String> VOCABULARY =
      List.of(
          "alpha", "beta", "gamma", "delta", "epsilon", "zeta", "running", "runs", "runner", "the",
          "of", "and", "café", "cafe", "naïve", "apple", "apples", "banana", "cherry", "date",
          "elder", "fig", "grape", "honey", "jam", "kiwi", "lemon", "mango", "nectar", "olive",
          "peach", "quince", "straße", "Zebra", "ZEBRAS", "42", "3.14");

  public static final List<String> TAGS =
      List.of("red", "green", "blue", "fast", "slow", "new", "old", "Big Cat");

  public static final List<String> CATEGORIES =
      List.of("books", "music", "films", "games", "tools");

  private RandomCorpus() {}

  /** Explicit mappings; the "note" field is left to dynamic mapping on purpose. */
  public static Mapping baseMapping() {
    Mapping mapping = Mapping.EMPTY;
    mapping = mapping.with(FieldMapping.text("title", "english"));
    mapping = mapping.with(FieldMapping.text("body", "standard"));
    mapping = mapping.with(FieldMapping.of("tags", FieldType.KEYWORD));
    mapping = mapping.with(FieldMapping.of("category", FieldType.KEYWORD));
    mapping = mapping.with(FieldMapping.of("price", FieldType.DOUBLE));
    mapping = mapping.with(FieldMapping.of("count", FieldType.LONG));
    mapping = mapping.with(FieldMapping.of("created", FieldType.DATE));
    mapping = mapping.with(FieldMapping.of("active", FieldType.BOOLEAN));
    return mapping;
  }

  public static List<BruteForceSearcher.Doc> docs(final Random random, final int count) {
    final List<BruteForceSearcher.Doc> docs = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      docs.add(new BruteForceSearcher.Doc("doc-" + i, source(random)));
    }
    return docs;
  }

  public static String words(final Random random, final int min, final int max) {
    final int n = min + random.nextInt(max - min + 1);
    final StringBuilder out = new StringBuilder();
    for (int i = 0; i < n; i++) {
      if (i > 0) {
        out.append(random.nextInt(8) == 0 ? ", " : " ");
      }
      out.append(word(random));
    }
    return out.toString();
  }

  public static String word(final Random random) {
    final double u = random.nextDouble();
    return VOCABULARY.get((int) (u * u * VOCABULARY.size()));
  }

  private static Map<String, Object> source(final Random random) {
    final Map<String, Object> source = new LinkedHashMap<>();
    if (random.nextInt(20) != 0) {
      source.put("title", words(random, 1, 6));
    }
    if (random.nextInt(10) != 0) {
      source.put("body", words(random, 5, 40));
    }
    if (random.nextBoolean()) {
      source.put("note", words(random, 1, 3));
    }
    final int tagCount = random.nextInt(4);
    if (tagCount > 0) {
      final List<String> tags = new ArrayList<>();
      for (int i = 0; i < tagCount; i++) {
        tags.add(TAGS.get(random.nextInt(TAGS.size())));
      }
      source.put("tags", tags);
    }
    if (random.nextInt(10) != 0) {
      source.put("category", CATEGORIES.get(random.nextInt(CATEGORIES.size())));
    }
    if (random.nextInt(5) != 0) {
      source.put("price", random.nextInt(1000) / 10.0);
    }
    if (random.nextInt(10) < 7) {
      source.put(
          "count",
          random.nextInt(10) == 0
              ? List.of(random.nextInt(50), random.nextInt(50))
              : (Object) random.nextInt(50));
    }
    if (random.nextInt(100) < 85) {
      final long millis = 1_577_836_800_000L + (long) random.nextInt(400) * 86_400_000L;
      source.put(
          "created",
          random.nextBoolean()
              ? (Object) millis
              : java.time.Instant.ofEpochMilli(millis).toString());
    }
    if (random.nextInt(10) != 0) {
      source.put("active", random.nextBoolean());
    }
    return source;
  }
}
