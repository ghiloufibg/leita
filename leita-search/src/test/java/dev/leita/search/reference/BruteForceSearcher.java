package dev.leita.search.reference;

import dev.leita.analysis.AnalyzerRegistry;
import dev.leita.analysis.Token;
import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.FieldValues;
import dev.leita.core.Mapping;
import dev.leita.core.SourceFlattener;
import dev.leita.core.TermOrder;
import dev.leita.search.SearchRequest;
import dev.leita.search.SearchResponse;
import dev.leita.search.SortSpec;
import dev.leita.search.agg.Aggregation;
import dev.leita.search.agg.AggregationResult;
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
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The correctness oracle: answers any request by scanning the raw documents, sharing no code with
 * the index structures. The engine must return the same hits, order and scores.
 */
public final class BruteForceSearcher {

  public record Doc(String id, Map<String, Object> source) {}

  private static final int POSITION_GAP = 100;

  private static final class FieldData {
    List<Token> tokens;
    Set<String> keywords;
    long[] numbers;

    boolean isEmpty() {
      if (tokens != null) {
        return tokens.isEmpty();
      }
      if (keywords != null) {
        return keywords.isEmpty();
      }
      return numbers.length == 0;
    }
  }

  private final Mapping mapping;
  private final List<Doc> docs;
  private final List<Map<String, FieldData>> data = new ArrayList<>();
  private final Map<String, long[]> statsCache = new HashMap<>();

  public BruteForceSearcher(final Mapping mapping, final List<Doc> docs) {
    this.mapping = mapping;
    this.docs = List.copyOf(docs);
    for (final Doc doc : docs) {
      data.add(analyze(doc));
    }
  }

  private Map<String, FieldData> analyze(final Doc doc) {
    final Map<String, FieldData> fields = new HashMap<>();
    for (final Map.Entry<String, List<Object>> entry :
        SourceFlattener.flatten(doc.source()).entrySet()) {
      final FieldMapping field = mapping.get(entry.getKey());
      store(fields, field, entry.getValue());
      if (field.type() == FieldType.TEXT) {
        final FieldMapping keyword = mapping.get(field.name() + ".keyword");
        if (keyword != null) {
          store(fields, keyword, entry.getValue());
        }
      }
    }
    return fields;
  }

  private static void store(
      final Map<String, FieldData> fields, final FieldMapping field, final List<Object> values) {
    final FieldData parsed = new FieldData();
    switch (field.type()) {
      case TEXT -> {
        parsed.tokens = new ArrayList<>();
        int base = 0;
        for (final Object value : values) {
          int last = -1;
          for (final Token token :
              AnalyzerRegistry.get(field.analyzer()).analyze(FieldValues.toKeyword(value))) {
            parsed.tokens.add(new Token(token.term(), base + token.position(), 0, 0));
            last = token.position();
          }
          if (last >= 0) {
            base += last + 1 + POSITION_GAP;
          }
        }
      }
      case KEYWORD -> {
        parsed.keywords = new LinkedHashSet<>();
        for (final Object value : values) {
          final String term = FieldValues.toKeyword(value);
          if (field.ignoreAbove() == 0 || term.length() <= field.ignoreAbove()) {
            parsed.keywords.add(term);
          }
        }
      }
      default -> {
        parsed.numbers = new long[values.size()];
        for (int i = 0; i < values.size(); i++) {
          parsed.numbers[i] = FieldValues.encodeNumeric(field.type(), values.get(i));
        }
        Arrays.sort(parsed.numbers);
      }
    }
    if (!parsed.isEmpty()) {
      fields.put(field.name(), parsed);
    }
  }

  // ---- statistics

  private long[] stats(final String field) {
    return statsCache.computeIfAbsent(
        field,
        f -> {
          long docCount = 0;
          long sumLength = 0;
          for (final Map<String, FieldData> doc : data) {
            final FieldData d = doc.get(f);
            if (d != null) {
              docCount++;
              if (d.tokens != null) {
                sumLength += d.tokens.size();
              }
            }
          }
          return new long[] {docCount, sumLength};
        });
  }

  private long docFreq(final String field, final String term) {
    long df = 0;
    for (final Map<String, FieldData> doc : data) {
      final FieldData d = doc.get(field);
      if (d == null) {
        continue;
      }
      if (d.tokens != null && d.tokens.stream().anyMatch(t -> t.term().equals(term))) {
        df++;
      } else if (d.keywords != null && d.keywords.contains(term)) {
        df++;
      }
    }
    return df;
  }

  // ---- query evaluation

  private Double eval(final Query query, final int d) {
    return switch (query) {
      case MatchAllQuery q -> 1.0;
      case TermQuery q -> term(q.field(), q.value(), d);
      case TermsQuery q -> anyTerm(q, d);
      case MatchQuery q -> match(q, d);
      case PhraseQuery q -> phrase(q, d);
      case RangeQuery q -> range(q, d);
      case PrefixQuery q -> prefix(q, d);
      case FuzzyQuery q -> fuzzy(q, d);
      case ExistsQuery q -> data.get(d).containsKey(q.field()) ? 1.0 : null;
      case BoolQuery q -> bool(q, d);
      case ConstantScoreQuery q -> eval(q.filter(), d) == null ? null : q.score();
    };
  }

  private Double anyTerm(final TermsQuery query, final int d) {
    for (final Object value : query.values()) {
      if (term(query.field(), value, d) != null) {
        return 1.0;
      }
    }
    return null;
  }

  private Double term(final String field, final Object value, final int d) {
    final FieldMapping fm = mapping.get(field);
    if (fm == null) {
      return null;
    }
    if (fm.type().hasPostings()) {
      return bm25(fm, FieldValues.toKeyword(value), d);
    }
    final FieldData fd = data.get(d).get(field);
    if (fd == null) {
      return null;
    }
    final long wanted = FieldValues.encodeNumeric(fm.type(), value);
    for (final long number : fd.numbers) {
      if (number == wanted) {
        return 1.0;
      }
    }
    return null;
  }

  private Double bm25(final FieldMapping fm, final String term, final int d) {
    final FieldData fd = data.get(d).get(fm.name());
    if (fd == null) {
      return null;
    }
    final long[] stats = stats(fm.name());
    final long df = docFreq(fm.name(), term);
    if (df == 0) {
      return null;
    }
    final double idf = Math.log(1 + (stats[0] - df + 0.5) / (df + 0.5));
    if (fm.type() == FieldType.KEYWORD) {
      if (!fd.keywords.contains(term)) {
        return null;
      }
      final double tf = 1;
      return idf * tf / (tf + 1.2);
    }
    final int tf = (int) fd.tokens.stream().filter(t -> t.term().equals(term)).count();
    if (tf == 0) {
      return null;
    }
    final double avgLength = (double) stats[1] / stats[0];
    final int length = fd.tokens.size();
    return idf * tf / (tf + 1.2 * (1 - 0.75 + 0.75 * length / avgLength));
  }

  private Double match(final MatchQuery query, final int d) {
    final FieldMapping fm = mapping.get(query.field());
    if (fm == null) {
      return null;
    }
    if (fm.type() != FieldType.TEXT) {
      return term(query.field(), query.text(), d);
    }
    final List<Token> tokens = AnalyzerRegistry.get(fm.analyzer()).analyze(query.text());
    if (tokens.isEmpty()) {
      return null;
    }
    double total = 0;
    int matched = 0;
    for (final Token token : tokens) {
      final Double score = bm25(fm, token.term(), d);
      if (score != null) {
        total += score;
        matched++;
      }
    }
    final boolean ok =
        query.operator() == MatchQuery.Operator.AND ? matched == tokens.size() : matched >= 1;
    return ok ? total : null;
  }

  private Double phrase(final PhraseQuery query, final int d) {
    final FieldMapping fm = mapping.get(query.field());
    if (fm == null) {
      return null;
    }
    if (fm.type() != FieldType.TEXT) {
      return term(query.field(), query.text(), d);
    }
    final List<Token> tokens = AnalyzerRegistry.get(fm.analyzer()).analyze(query.text());
    if (tokens.isEmpty()) {
      return null;
    }
    if (tokens.size() == 1) {
      return bm25(fm, tokens.get(0).term(), d);
    }
    final long[] stats = stats(fm.name());
    double idf = 0;
    for (final Token token : tokens) {
      final long df = docFreq(fm.name(), token.term());
      if (df == 0) {
        return null;
      }
      idf += Math.log(1 + (stats[0] - df + 0.5) / (df + 0.5));
    }
    final FieldData fd = data.get(d).get(fm.name());
    if (fd == null) {
      return null;
    }
    final Map<String, Set<Integer>> positions = new HashMap<>();
    for (final Token token : fd.tokens) {
      positions.computeIfAbsent(token.term(), k -> new TreeSet<>()).add(token.position());
    }
    int freq = 0;
    final Set<Integer> starts = positions.getOrDefault(tokens.get(0).term(), Set.of());
    for (final int start : starts) {
      boolean all = true;
      for (final Token token : tokens) {
        final int wanted = start + token.position() - tokens.get(0).position();
        if (!positions.getOrDefault(token.term(), Set.of()).contains(wanted)) {
          all = false;
          break;
        }
      }
      if (all) {
        freq++;
      }
    }
    if (freq == 0) {
      return null;
    }
    final double avgLength = (double) stats[1] / stats[0];
    final int length = fd.tokens.size();
    return idf * freq / (freq + 1.2 * (1 - 0.75 + 0.75 * length / avgLength));
  }

  private Double range(final RangeQuery query, final int d) {
    final FieldMapping fm = mapping.get(query.field());
    if (fm == null) {
      return null;
    }
    final FieldData fd = data.get(d).get(fm.name());
    if (fd == null) {
      return null;
    }
    if (fm.type() == FieldType.KEYWORD) {
      for (final String term : fd.keywords) {
        if (inKeywordRange(term, query)) {
          return 1.0;
        }
      }
      return null;
    }
    for (final long encoded : fd.numbers) {
      if (inNumericRange(fm.type(), encoded, query)) {
        return 1.0;
      }
    }
    return null;
  }

  private static boolean inKeywordRange(final String term, final RangeQuery query) {
    if (query.lower() != null) {
      final int cmp = TermOrder.compare(term, FieldValues.toKeyword(query.lower().value()));
      if (cmp < 0 || (cmp == 0 && !query.lower().inclusive())) {
        return false;
      }
    }
    if (query.upper() != null) {
      final int cmp = TermOrder.compare(term, FieldValues.toKeyword(query.upper().value()));
      return cmp < 0 || (cmp == 0 && query.upper().inclusive());
    }
    return true;
  }

  private static boolean inNumericRange(
      final FieldType type, final long encoded, final RangeQuery query) {
    if (query.lower() != null) {
      final int cmp = compareToBound(type, encoded, query.lower().value());
      if (cmp < 0 || (cmp == 0 && !query.lower().inclusive())) {
        return false;
      }
    }
    if (query.upper() != null) {
      final int cmp = compareToBound(type, encoded, query.upper().value());
      return cmp < 0 || (cmp == 0 && query.upper().inclusive());
    }
    return true;
  }

  private static int compareToBound(final FieldType type, final long encoded, final Object bound) {
    if (type == FieldType.DOUBLE) {
      return Double.compare(FieldValues.sortableToDouble(encoded), FieldValues.toDouble(bound));
    }
    return new BigDecimal(encoded).compareTo(decimalBound(type, bound));
  }

  private static BigDecimal decimalBound(final FieldType type, final Object bound) {
    return switch (type) {
      case DATE -> new BigDecimal(FieldValues.toDateMillis(bound));
      case BOOLEAN -> new BigDecimal(FieldValues.toBoolean(bound) ? 1 : 0);
      default ->
          bound instanceof Number n
              ? new BigDecimal(n.toString())
              : new BigDecimal(bound.toString());
    };
  }

  private Double prefix(final PrefixQuery query, final int d) {
    final FieldData fd = data.get(d).get(query.field());
    if (fd == null) {
      return null;
    }
    for (final String term : termsOf(fd)) {
      if (term.startsWith(query.prefix())) {
        return 1.0;
      }
    }
    return null;
  }

  private Double fuzzy(final FuzzyQuery query, final int d) {
    final FieldData fd = data.get(d).get(query.field());
    if (fd == null) {
      return null;
    }
    final int maxEdits = query.resolvedMaxEdits();
    for (final String term : termsOf(fd)) {
      if (editDistance(term, query.value()) <= maxEdits) {
        return 1.0;
      }
    }
    return null;
  }

  private static Set<String> termsOf(final FieldData fd) {
    if (fd.keywords != null) {
      return fd.keywords;
    }
    final Set<String> terms = new LinkedHashSet<>();
    for (final Token token : fd.tokens) {
      terms.add(token.term());
    }
    return terms;
  }

  /** Optimal string alignment distance, written as a memoised recursion to stay independent. */
  private static int editDistance(final String a, final String b) {
    final Map<Long, Integer> memo = new HashMap<>();
    return distance(a, b, a.length(), b.length(), memo);
  }

  private static int distance(
      final String a, final String b, final int i, final int j, final Map<Long, Integer> memo) {
    if (i == 0) {
      return j;
    }
    if (j == 0) {
      return i;
    }
    final long key = ((long) i << 32) | j;
    final Integer cached = memo.get(key);
    if (cached != null) {
      return cached;
    }
    final int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
    int best =
        Math.min(
            Math.min(distance(a, b, i - 1, j, memo) + 1, distance(a, b, i, j - 1, memo) + 1),
            distance(a, b, i - 1, j - 1, memo) + cost);
    if (i > 1
        && j > 1
        && a.charAt(i - 1) == b.charAt(j - 2)
        && a.charAt(i - 2) == b.charAt(j - 1)) {
      best = Math.min(best, distance(a, b, i - 2, j - 2, memo) + 1);
    }
    memo.put(key, best);
    return best;
  }

  private Double bool(final BoolQuery query, final int d) {
    final List<Query> must = new ArrayList<>(query.must());
    if (!query.hasPositiveClause()) {
      must.add(new MatchAllQuery());
    }
    double total = 0;
    for (final Query clause : must) {
      final Double score = eval(clause, d);
      if (score == null) {
        return null;
      }
      total += score;
    }
    for (final Query clause : query.filter()) {
      if (eval(clause, d) == null) {
        return null;
      }
    }
    for (final Query clause : query.mustNot()) {
      if (eval(clause, d) != null) {
        return null;
      }
    }
    final boolean shouldOnly = must.isEmpty() && query.filter().isEmpty();
    final int required =
        shouldOnly
            ? Math.max(query.effectiveMinimumShouldMatch(), 1)
            : query.effectiveMinimumShouldMatch();
    int matched = 0;
    double shouldTotal = 0;
    for (final Query clause : query.should()) {
      final Double score = eval(clause, d);
      if (score != null) {
        matched++;
        shouldTotal += score;
      }
    }
    if (matched < required) {
      return null;
    }
    if (shouldOnly && matched == 0) {
      return null;
    }
    // must scores are summed first, then the matching should scores, as the engine does
    double result = 0;
    for (final Query clause : must) {
      result += eval(clause, d);
    }
    for (final Query clause : query.should()) {
      final Double score = eval(clause, d);
      if (score != null) {
        result += score;
      }
    }
    return result;
  }

  // ---- search

  private record Match(int doc, double score, Object[] keys) {}

  public SearchResponse search(final SearchRequest request) {
    final List<SortSpec> sort =
        request.sort().isEmpty() ? List.of(SortSpec.byScore()) : request.sort();
    final List<Match> matches = new ArrayList<>();
    for (int d = 0; d < docs.size(); d++) {
      final Double score = eval(request.query(), d);
      if (score != null) {
        matches.add(new Match(d, score, sortKeys(sort, d, score)));
      }
    }
    matches.sort(order(sort));
    final List<SearchResponse.Hit> hits = new ArrayList<>();
    final int end = Math.min(request.from() + request.size(), matches.size());
    for (int i = Math.min(request.from(), end); i < end; i++) {
      final Match match = matches.get(i);
      final boolean scoreSort = sort.stream().anyMatch(SortSpec::isScore);
      hits.add(
          new SearchResponse.Hit(
              docs.get(match.doc).id(),
              scoreSort ? match.score : Double.NaN,
              request.sort().isEmpty() ? List.of() : externalKeys(sort, match.keys),
              request.fetchSource() ? docs.get(match.doc).source() : null,
              Map.of()));
    }
    final Map<String, AggregationResult> aggregations = new LinkedHashMap<>();
    for (final Map.Entry<String, Aggregation> entry : request.aggregations().entrySet()) {
      aggregations.put(entry.getKey(), aggregate(entry.getValue(), matches));
    }
    return new SearchResponse(matches.size(), hits, aggregations, 0);
  }

  private Object[] sortKeys(final List<SortSpec> sort, final int d, final double score) {
    final Object[] keys = new Object[sort.size()];
    for (int i = 0; i < keys.length; i++) {
      final SortSpec spec = sort.get(i);
      if (spec.isScore()) {
        keys[i] = score;
      } else if (SortSpec.ID.equals(spec.field())) {
        keys[i] = docs.get(d).id();
      } else {
        final FieldData fd = data.get(d).get(spec.field());
        if (fd == null) {
          keys[i] = null;
        } else if (fd.keywords != null) {
          final List<String> sorted = new ArrayList<>(fd.keywords);
          sorted.sort(TermOrder.COMPARATOR);
          keys[i] = spec.ascending() ? sorted.get(0) : sorted.get(sorted.size() - 1);
        } else {
          keys[i] = spec.ascending() ? fd.numbers[0] : fd.numbers[fd.numbers.length - 1];
        }
      }
    }
    return keys;
  }

  private Comparator<Match> order(final List<SortSpec> sort) {
    return (a, b) -> {
      for (int i = 0; i < sort.size(); i++) {
        final int cmp = compareKeys(a.keys[i], b.keys[i], sort.get(i).ascending());
        if (cmp != 0) {
          return cmp;
        }
      }
      return TermOrder.compare(docs.get(a.doc).id(), docs.get(b.doc).id());
    };
  }

  @SuppressWarnings("unchecked")
  private static int compareKeys(final Object a, final Object b, final boolean ascending) {
    if (a == null || b == null) {
      return a == b ? 0 : (a == null ? 1 : -1);
    }
    final int cmp =
        a instanceof String sa
            ? TermOrder.compare(sa, (String) b)
            : ((Comparable<Object>) a).compareTo(b);
    return ascending ? cmp : -cmp;
  }

  private List<Object> externalKeys(final List<SortSpec> sort, final Object[] keys) {
    final List<Object> values = new ArrayList<>();
    for (int i = 0; i < keys.length; i++) {
      final FieldMapping fm = sort.get(i).isScore() ? null : mapping.get(sort.get(i).field());
      if (keys[i] != null && fm != null && fm.type().isNumeric()) {
        values.add(FieldValues.decodeNumeric(fm.type(), (Long) keys[i]));
      } else {
        values.add(keys[i]);
      }
    }
    return values;
  }

  // ---- aggregations

  private AggregationResult aggregate(final Aggregation aggregation, final List<Match> matches) {
    final FieldMapping fm = mapping.get(aggregation.field());
    return switch (aggregation) {
      case Aggregation.TermsAggregation terms -> terms(terms, fm, matches);
      case Aggregation.RangeAggregation range -> ranges(range, fm, matches);
      case Aggregation.HistogramAggregation histogram -> histogram(histogram, fm, matches);
      case Aggregation.StatsAggregation stats -> stats(stats, fm, matches);
    };
  }

  private static double decoded(final FieldType type, final long encoded) {
    return type == FieldType.DOUBLE ? FieldValues.sortableToDouble(encoded) : (double) encoded;
  }

  private AggregationResult terms(
      final Aggregation.TermsAggregation aggregation,
      final FieldMapping fm,
      final List<Match> matches) {
    final Map<Object, Long> counts = new HashMap<>();
    for (final Match match : matches) {
      final FieldData fd = data.get(match.doc).get(fm.name());
      if (fd == null) {
        continue;
      }
      if (fd.keywords != null) {
        fd.keywords.forEach(k -> counts.merge(k, 1L, Long::sum));
      } else {
        Arrays.stream(fd.numbers)
            .distinct()
            .forEach(n -> counts.merge(FieldValues.decodeNumeric(fm.type(), n), 1L, Long::sum));
      }
    }
    final List<Map.Entry<Object, Long>> entries = new ArrayList<>(counts.entrySet());
    entries.sort(
        (a, b) -> {
          final int byCount = Long.compare(b.getValue(), a.getValue());
          if (byCount != 0) {
            return byCount;
          }
          return a.getKey() instanceof String sa
              ? TermOrder.compare(sa, (String) b.getKey())
              : compareComparable(a.getKey(), b.getKey());
        });
    final List<AggregationResult.Bucket> buckets = new ArrayList<>();
    long other = 0;
    for (int i = 0; i < entries.size(); i++) {
      if (i < aggregation.size()) {
        buckets.add(
            new AggregationResult.Bucket(entries.get(i).getKey(), entries.get(i).getValue()));
      } else {
        other += entries.get(i).getValue();
      }
    }
    return new AggregationResult.TermsResult(buckets, other);
  }

  @SuppressWarnings("unchecked")
  private static int compareComparable(final Object a, final Object b) {
    return ((Comparable<Object>) a).compareTo(b);
  }

  private AggregationResult ranges(
      final Aggregation.RangeAggregation aggregation,
      final FieldMapping fm,
      final List<Match> matches) {
    final List<AggregationResult.Bucket> buckets = new ArrayList<>();
    for (final Aggregation.RangeAggregation.Range range : aggregation.ranges()) {
      long count = 0;
      for (final Match match : matches) {
        final FieldData fd = data.get(match.doc).get(fm.name());
        if (fd == null) {
          continue;
        }
        for (final long encoded : fd.numbers) {
          final double value = decoded(fm.type(), encoded);
          if ((range.from() == null || value >= range.from())
              && (range.to() == null || value < range.to())) {
            count++;
            break;
          }
        }
      }
      final String key =
          range.key() != null
              ? range.key()
              : (range.from() == null ? "*" : range.from().toString())
                  + "-"
                  + (range.to() == null ? "*" : range.to().toString());
      buckets.add(new AggregationResult.Bucket(key, count));
    }
    return new AggregationResult.RangeResult(buckets);
  }

  private AggregationResult histogram(
      final Aggregation.HistogramAggregation aggregation,
      final FieldMapping fm,
      final List<Match> matches) {
    final boolean integral =
        fm.type() != FieldType.DOUBLE
            && aggregation.interval() == Math.rint(aggregation.interval())
            && aggregation.offset() == Math.rint(aggregation.offset());
    final TreeMap<Long, Long> counts = new TreeMap<>();
    for (final Match match : matches) {
      final FieldData fd = data.get(match.doc).get(fm.name());
      if (fd == null) {
        continue;
      }
      final Set<Long> indexes = new TreeSet<>();
      for (final long encoded : fd.numbers) {
        indexes.add(
            integral
                ? Math.floorDiv(
                    encoded - (long) aggregation.offset(), (long) aggregation.interval())
                : (long)
                    Math.floor(
                        (decoded(fm.type(), encoded) - aggregation.offset())
                            / aggregation.interval()));
      }
      indexes.forEach(i -> counts.merge(i, 1L, Long::sum));
    }
    final List<AggregationResult.Bucket> buckets = new ArrayList<>();
    if (!counts.isEmpty()) {
      for (long index = counts.firstKey(); index <= counts.lastKey(); index++) {
        final Object key =
            integral
                ? (Object) (index * (long) aggregation.interval() + (long) aggregation.offset())
                : (Object) (index * aggregation.interval() + aggregation.offset());
        buckets.add(new AggregationResult.Bucket(key, counts.getOrDefault(index, 0L)));
      }
    }
    return new AggregationResult.HistogramResult(buckets);
  }

  private AggregationResult stats(
      final Aggregation.StatsAggregation aggregation,
      final FieldMapping fm,
      final List<Match> matches) {
    long count = 0;
    double min = Double.POSITIVE_INFINITY;
    double max = Double.NEGATIVE_INFINITY;
    double sum = 0;
    for (final Match match : matches) {
      final FieldData fd = data.get(match.doc).get(fm.name());
      if (fd == null) {
        continue;
      }
      for (final long encoded : fd.numbers) {
        final double value = decoded(fm.type(), encoded);
        count++;
        min = Math.min(min, value);
        max = Math.max(max, value);
        sum += value;
      }
    }
    if (count == 0) {
      return new AggregationResult.StatsResult(0, null, null, 0, null);
    }
    return new AggregationResult.StatsResult(count, min, max, sum, sum / count);
  }
}
