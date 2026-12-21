package dev.leita.bench;

import dev.leita.analysis.AnalyzerRegistry;
import dev.leita.analysis.Token;
import dev.leita.search.query.BoolQuery;
import dev.leita.search.query.FuzzyQuery;
import dev.leita.search.query.MatchQuery;
import dev.leita.search.query.PhraseQuery;
import dev.leita.search.query.PrefixQuery;
import dev.leita.search.query.Query;
import dev.leita.search.query.TermQuery;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Queries chosen by how frequent their terms are, so latency can be read against posting sizes. */
public final class Workload {

  public record Named(String name, Query query, int size) {}

  private Workload() {}

  public static List<String> names() {
    return List.of(
        "term-frequent",
        "term-medium",
        "term-rare",
        "or-two-medium",
        "and-frequent-medium",
        "or-three-top100",
        "phrase",
        "bool-filter",
        "prefix",
        "fuzzy");
  }

  public static Map<String, Named> build(final List<BenchDoc> docs) {
    final Map<String, Integer> documentFrequency = new HashMap<>();
    final Map<String, Integer> bigrams = new HashMap<>();
    for (final BenchDoc doc : docs.subList(0, Math.min(docs.size(), 20_000))) {
      final List<Token> tokens = AnalyzerRegistry.get("english").analyze(doc.body());
      final java.util.Set<String> seen = new java.util.HashSet<>();
      for (int i = 0; i < tokens.size(); i++) {
        if (seen.add(tokens.get(i).term())) {
          documentFrequency.merge(tokens.get(i).term(), 1, Integer::sum);
        }
        if (i + 1 < tokens.size() && tokens.get(i + 1).position() == tokens.get(i).position() + 1) {
          bigrams.merge(tokens.get(i).term() + " " + tokens.get(i + 1).term(), 1, Integer::sum);
        }
      }
    }
    final List<String> byFrequency =
        documentFrequency.entrySet().stream()
            .filter(
                e -> e.getKey().length() > 3 && e.getKey().chars().allMatch(Character::isLetter))
            .sorted(
                Map.Entry.<String, Integer>comparingByValue()
                    .reversed()
                    .thenComparing(Map.Entry.comparingByKey()))
            .map(Map.Entry::getKey)
            .toList();
    final String frequent = byFrequency.get(Math.min(5, byFrequency.size() - 1));
    final String medium1 = byFrequency.get(Math.min(300, byFrequency.size() - 1));
    final String medium2 = byFrequency.get(Math.min(450, byFrequency.size() - 1));
    final String rare =
        byFrequency.get(Math.min(byFrequency.size() - 1, Math.max(0, byFrequency.size() * 3 / 4)));
    final String bigram =
        bigrams.entrySet().stream()
            .filter(e -> e.getKey().chars().allMatch(c -> Character.isLetter(c) || c == ' '))
            .max(
                Map.Entry.<String, Integer>comparingByValue()
                    .thenComparing(Map.Entry.comparingByKey()))
            .orElseThrow()
            .getKey();
    final String category = docs.get(0).category();

    final Map<String, Named> workload = new LinkedHashMap<>();
    add(workload, "term-frequent", new TermQuery("body", frequent), 10);
    add(workload, "term-medium", new TermQuery("body", medium1), 10);
    add(workload, "term-rare", new TermQuery("body", rare), 10);
    add(
        workload,
        "or-two-medium",
        new MatchQuery("body", medium1 + " " + medium2, MatchQuery.Operator.OR),
        10);
    add(
        workload,
        "and-frequent-medium",
        new MatchQuery("body", frequent + " " + medium1, MatchQuery.Operator.AND),
        10);
    add(
        workload,
        "or-three-top100",
        new MatchQuery("body", frequent + " " + medium1 + " " + medium2, MatchQuery.Operator.OR),
        100);
    add(workload, "phrase", new PhraseQuery("body", bigram), 10);
    add(
        workload,
        "bool-filter",
        new BoolQuery(
            List.of(new MatchQuery("body", medium1)),
            List.of(),
            List.of(new TermQuery("category", category)),
            List.of(),
            BoolQuery.DEFAULT_MINIMUM_SHOULD_MATCH),
        10);
    add(workload, "prefix", new PrefixQuery("body", medium1.substring(0, 3)), 10);
    add(
        workload,
        "fuzzy",
        new FuzzyQuery("body", medium1.substring(0, medium1.length() - 1) + "x", 1),
        10);
    return workload;
  }

  private static void add(
      final Map<String, Named> workload, final String name, final Query query, final int size) {
    workload.put(name, new Named(name, query, size));
  }

  /** The queries as plain term lists, for engines that build their own query objects. */
  public static List<String> terms(final Map<String, Named> workload) {
    final List<String> terms = new ArrayList<>();
    workload.values().forEach(n -> terms.add(n.name()));
    return terms;
  }
}
