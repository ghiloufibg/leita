package dev.leita.search.reference;

import dev.leita.analysis.AnalyzerRegistry;
import dev.leita.analysis.Token;
import dev.leita.core.FieldMapping;
import dev.leita.core.Mapping;
import dev.leita.search.SearchRequest;
import dev.leita.search.SortSpec;
import dev.leita.search.agg.Aggregation;
import dev.leita.search.query.BoolQuery;
import dev.leita.search.query.ConstantScoreQuery;
import dev.leita.search.query.ExistsQuery;
import dev.leita.search.query.FuzzyQuery;
import dev.leita.search.query.MatchAllQuery;
import dev.leita.search.query.MatchQuery;
import dev.leita.search.query.PhraseQuery;
import dev.leita.search.query.PrefixQuery;
import dev.leita.search.query.Query;
import dev.leita.search.query.RangeQuery;
import dev.leita.search.query.TermQuery;
import dev.leita.search.query.TermsQuery;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Random queries, sorts and aggregations covering every query type. */
public final class RandomQueries {

  private static final List<String> TEXT_FIELDS = List.of("title", "body", "note");
  private static final List<String> KEYWORD_FIELDS = List.of("tags", "category", "note.keyword");

  private final Random random;
  private final Mapping mapping;
  private final List<BruteForceSearcher.Doc> docs;

  public RandomQueries(
      final Random random, final Mapping mapping, final List<BruteForceSearcher.Doc> docs) {
    this.random = random;
    this.mapping = mapping;
    this.docs = docs;
  }

  public SearchRequest nextRequest() {
    final Map<String, Aggregation> aggregations = new LinkedHashMap<>();
    if (random.nextInt(3) == 0) {
      aggregations.put("agg", aggregation());
    }
    return new SearchRequest(
        query(3), random.nextInt(4), random.nextInt(16), sort(), aggregations, null, true);
  }

  private List<SortSpec> sort() {
    return switch (random.nextInt(8)) {
      case 0 -> List.of(new SortSpec("price", random.nextBoolean()));
      case 1 -> List.of(new SortSpec("count", false), new SortSpec(SortSpec.ID, true));
      case 2 ->
          List.of(new SortSpec("category", random.nextBoolean()), new SortSpec("price", true));
      case 3 -> List.of(new SortSpec("created", random.nextBoolean()));
      case 4 -> List.of(new SortSpec("tags", random.nextBoolean()));
      case 5 -> List.of(new SortSpec(SortSpec.SCORE, true));
      default -> List.of();
    };
  }

  private Aggregation aggregation() {
    return switch (random.nextInt(8)) {
      case 0 -> new Aggregation.TermsAggregation("category", 3);
      case 1 -> new Aggregation.TermsAggregation("tags", 10);
      case 2 -> new Aggregation.TermsAggregation("count", 5);
      case 3 -> new Aggregation.TermsAggregation("active", 10);
      case 4 ->
          new Aggregation.RangeAggregation(
              "price",
              List.of(
                  new Aggregation.RangeAggregation.Range(null, null, 25.0),
                  new Aggregation.RangeAggregation.Range("mid", 25.0, 75.0),
                  new Aggregation.RangeAggregation.Range(null, 75.0, null)));
      case 5 -> new Aggregation.HistogramAggregation("count", 5, 0);
      case 6 -> new Aggregation.HistogramAggregation("price", 12.5, 3.0);
      default ->
          new Aggregation.StatsAggregation(
              List.of("price", "count", "created").get(random.nextInt(3)));
    };
  }

  public Query query(final int depth) {
    final int choice = random.nextInt(depth > 0 ? 16 : 13);
    return switch (choice) {
      case 0 -> random.nextInt(4) == 0 ? new MatchAllQuery() : textMatch();
      case 1, 2 -> textMatch();
      case 3 -> phrase();
      case 4 -> keywordTerm();
      case 5 -> numericTerm();
      case 6 -> textTerm();
      case 7 -> range();
      case 8 -> prefix();
      case 9 -> fuzzy();
      case 10 -> new ExistsQuery(allFields().get(random.nextInt(allFields().size())));
      case 11 -> terms();
      case 12 -> new ConstantScoreQuery(textMatch(), 2.5);
      case 13 -> bool(depth);
      case 14 -> bool(depth);
      default -> new ConstantScoreQuery(bool(depth - 1), 0.5);
    };
  }

  private List<String> allFields() {
    return new ArrayList<>(mapping.fields().keySet());
  }

  private String textField() {
    return TEXT_FIELDS.get(random.nextInt(TEXT_FIELDS.size()));
  }

  private String text(final int min, final int max) {
    return RandomCorpus.words(random, min, max);
  }

  private Query textMatch() {
    return new MatchQuery(
        textField(),
        text(1, 3),
        random.nextBoolean() ? MatchQuery.Operator.AND : MatchQuery.Operator.OR);
  }

  /** Phrases are cut from a real document half of the time, so some of them match. */
  private Query phrase() {
    final String field = textField();
    if (random.nextBoolean() && !docs.isEmpty()) {
      final Object source = docs.get(random.nextInt(docs.size())).source().get(field);
      if (source instanceof String text) {
        final String[] words = text.split("[ ,]+");
        final int start = random.nextInt(words.length);
        final int end = Math.min(words.length, start + 2 + random.nextInt(2));
        return new PhraseQuery(
            field, String.join(" ", java.util.Arrays.copyOfRange(words, start, end)));
      }
    }
    return new PhraseQuery(field, text(2, 3));
  }

  private Query textTerm() {
    final String field = textField();
    final FieldMapping fm = mapping.get(field);
    final List<Token> tokens =
        AnalyzerRegistry.get(fm.analyzer()).analyze(RandomCorpus.word(random));
    final String term = tokens.isEmpty() ? "nothing" : tokens.get(0).term();
    return new TermQuery(field, random.nextInt(10) == 0 ? "absent" : term);
  }

  private Query keywordTerm() {
    return switch (random.nextInt(3)) {
      case 0 ->
          new TermQuery("tags", RandomCorpus.TAGS.get(random.nextInt(RandomCorpus.TAGS.size())));
      case 1 -> new TermQuery("category", RandomCorpus.CATEGORIES.get(random.nextInt(5)));
      default -> new TermQuery("note.keyword", text(1, 3));
    };
  }

  private Query numericTerm() {
    return switch (random.nextInt(3)) {
      case 0 -> new TermQuery("count", random.nextInt(50));
      case 1 -> new TermQuery("active", random.nextBoolean());
      default -> new TermQuery("price", random.nextInt(1000) / 10.0);
    };
  }

  private Query terms() {
    final List<Object> values = new ArrayList<>();
    final int n = random.nextInt(4);
    for (int i = 0; i < n; i++) {
      values.add(RandomCorpus.CATEGORIES.get(random.nextInt(5)));
    }
    return new TermsQuery("category", values);
  }

  private Query range() {
    final boolean lowerInclusive = random.nextBoolean();
    final boolean upperInclusive = random.nextBoolean();
    return switch (random.nextInt(5)) {
      case 0 ->
          new RangeQuery(
              "price",
              random.nextBoolean()
                  ? new RangeQuery.Bound(random.nextInt(100) / 1.0, lowerInclusive)
                  : null,
              new RangeQuery.Bound(random.nextInt(100) + 0.5, upperInclusive));
      case 1 ->
          new RangeQuery(
              "count",
              new RangeQuery.Bound(random.nextInt(25), lowerInclusive),
              random.nextBoolean()
                  ? new RangeQuery.Bound(25 + random.nextInt(25), upperInclusive)
                  : null);
      case 2 ->
          new RangeQuery(
              "created",
              new RangeQuery.Bound("2020-0" + (1 + random.nextInt(9)) + "-15", lowerInclusive),
              new RangeQuery.Bound(
                  "2020-" + (10 + random.nextInt(3)) + "-20T00:00:00Z", upperInclusive));
      case 3 ->
          new RangeQuery(
              "category",
              new RangeQuery.Bound(RandomCorpus.CATEGORIES.get(random.nextInt(5)), lowerInclusive),
              null);
      default ->
          new RangeQuery(
              "count",
              null,
              new RangeQuery.Bound(
                  random.nextInt(50) + (random.nextBoolean() ? 0.5 : 0), upperInclusive));
    };
  }

  private Query prefix() {
    final String field = random.nextBoolean() ? textField() : "tags";
    final String word = field.equals("tags") ? "bl" : RandomCorpus.word(random).toLowerCase();
    return new PrefixQuery(
        field, word.substring(0, Math.min(word.length(), 1 + random.nextInt(3))));
  }

  private Query fuzzy() {
    final String field = random.nextBoolean() ? textField() : "category";
    final String base =
        field.equals("category")
            ? RandomCorpus.CATEGORIES.get(random.nextInt(5))
            : RandomCorpus.word(random).toLowerCase();
    final StringBuilder mutated = new StringBuilder(base);
    if (mutated.length() > 2 && random.nextBoolean()) {
      mutated.setCharAt(1, 'x');
    }
    final int[] edits = {FuzzyQuery.AUTO, 0, 1, 2};
    return new FuzzyQuery(field, mutated.toString(), edits[random.nextInt(edits.length)]);
  }

  private BoolQuery bool(final int depth) {
    return new BoolQuery(
        clauses(depth - 1, 2),
        clauses(depth - 1, 3),
        clauses(depth - 1, 2),
        clauses(depth - 1, 1),
        random.nextInt(4) == 0 ? random.nextInt(3) : BoolQuery.DEFAULT_MINIMUM_SHOULD_MATCH);
  }

  private List<Query> clauses(final int depth, final int max) {
    final List<Query> clauses = new ArrayList<>();
    final int n = random.nextInt(max + 1);
    for (int i = 0; i < n; i++) {
      clauses.add(query(Math.max(depth, 0)));
    }
    return clauses;
  }
}
