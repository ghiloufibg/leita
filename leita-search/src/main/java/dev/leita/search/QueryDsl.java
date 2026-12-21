package dev.leita.search;

import dev.leita.core.LeitaQueryException;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Parses the Elasticsearch-shaped JSON query language, already decoded into maps and lists. */
public final class QueryDsl {

  private QueryDsl() {}

  public static Query parse(final Object node) {
    final Map<String, Object> body = asObject(node, "query");
    if (body.size() != 1) {
      throw new LeitaQueryException("a query must have exactly one type, found " + body.keySet());
    }
    final Map.Entry<String, Object> entry = body.entrySet().iterator().next();
    final String type = entry.getKey();
    final Object value = entry.getValue();
    return switch (type) {
      case "match_all" -> {
        asObject(value, type);
        yield new MatchAllQuery();
      }
      case "term" -> term(value);
      case "terms" -> terms(value);
      case "match" -> match(value);
      case "match_phrase" -> matchPhrase(value);
      case "range" -> range(value);
      case "prefix" -> prefix(value);
      case "fuzzy" -> fuzzy(value);
      case "exists" -> exists(value);
      case "bool" -> bool(value);
      case "constant_score" -> constantScore(value);
      default -> throw new LeitaQueryException("unknown query type [" + type + "]");
    };
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> asObject(final Object node, final String what) {
    if (node instanceof Map<?, ?> map) {
      return (Map<String, Object>) map;
    }
    throw new LeitaQueryException("[" + what + "] must be an object");
  }

  private static Map.Entry<String, Object> singleField(final Object node, final String type) {
    final Map<String, Object> body = asObject(node, type);
    if (body.size() != 1) {
      throw new LeitaQueryException("[" + type + "] query must name exactly one field");
    }
    return body.entrySet().iterator().next();
  }

  private static Object valueOf(final Object spec, final String type, final Set<String> allowed) {
    if (!(spec instanceof Map<?, ?>)) {
      return spec;
    }
    final Map<String, Object> options = asObject(spec, type);
    for (final String key : options.keySet()) {
      if (!allowed.contains(key)) {
        throw new LeitaQueryException("[" + type + "] query does not support [" + key + "]");
      }
    }
    return options.get(allowed.iterator().next());
  }

  private static Query term(final Object node) {
    final Map.Entry<String, Object> field = singleField(node, "term");
    final Object value = valueOf(field.getValue(), "term", orderedSet("value"));
    requireScalar(value, "term", field.getKey());
    return new TermQuery(field.getKey(), value);
  }

  private static Set<String> orderedSet(final String... values) {
    return new java.util.LinkedHashSet<>(List.of(values));
  }

  private static void requireScalar(final Object value, final String type, final String field) {
    if (value == null || value instanceof Map<?, ?> || value instanceof List<?>) {
      throw new LeitaQueryException("[" + type + "] query on [" + field + "] needs a single value");
    }
  }

  private static Query terms(final Object node) {
    final Map<String, Object> body = asObject(node, "terms");
    if (body.size() != 1) {
      throw new LeitaQueryException("[terms] query must name exactly one field");
    }
    final Map.Entry<String, Object> field = body.entrySet().iterator().next();
    if (!(field.getValue() instanceof List<?> values)) {
      throw new LeitaQueryException("[terms] query on [" + field.getKey() + "] needs an array");
    }
    final List<Object> list = new ArrayList<>();
    for (final Object value : values) {
      requireScalar(value, "terms", field.getKey());
      list.add(value);
    }
    return new TermsQuery(field.getKey(), list);
  }

  private static Query match(final Object node) {
    final Map.Entry<String, Object> field = singleField(node, "match");
    final Object spec = field.getValue();
    MatchQuery.Operator operator = MatchQuery.Operator.OR;
    Object text = spec;
    if (spec instanceof Map<?, ?>) {
      final Map<String, Object> options = asObject(spec, "match");
      for (final String key : options.keySet()) {
        if (!key.equals("query") && !key.equals("operator")) {
          throw new LeitaQueryException("[match] query does not support [" + key + "]");
        }
      }
      text = options.get("query");
      if (options.containsKey("operator")) {
        operator = parseOperator(options.get("operator"));
      }
    }
    requireScalar(text, "match", field.getKey());
    return new MatchQuery(field.getKey(), String.valueOf(text), operator);
  }

  private static MatchQuery.Operator parseOperator(final Object value) {
    try {
      return MatchQuery.Operator.valueOf(String.valueOf(value).toUpperCase(Locale.ROOT));
    } catch (final IllegalArgumentException e) {
      throw new LeitaQueryException("[match] operator must be [or] or [and], got [" + value + "]");
    }
  }

  private static Query matchPhrase(final Object node) {
    final Map.Entry<String, Object> field = singleField(node, "match_phrase");
    final Object text = valueOf(field.getValue(), "match_phrase", orderedSet("query"));
    requireScalar(text, "match_phrase", field.getKey());
    return new PhraseQuery(field.getKey(), String.valueOf(text));
  }

  private static Query range(final Object node) {
    final Map.Entry<String, Object> field = singleField(node, "range");
    final Map<String, Object> options = asObject(field.getValue(), "range");
    RangeQuery.Bound lower = null;
    RangeQuery.Bound upper = null;
    for (final Map.Entry<String, Object> option : options.entrySet()) {
      requireScalar(option.getValue(), "range", field.getKey());
      switch (option.getKey()) {
        case "gt" -> lower = new RangeQuery.Bound(option.getValue(), false);
        case "gte" -> lower = new RangeQuery.Bound(option.getValue(), true);
        case "lt" -> upper = new RangeQuery.Bound(option.getValue(), false);
        case "lte" -> upper = new RangeQuery.Bound(option.getValue(), true);
        default ->
            throw new LeitaQueryException(
                "[range] query does not support [" + option.getKey() + "]");
      }
    }
    if (lower == null && upper == null) {
      throw new LeitaQueryException("[range] query on [" + field.getKey() + "] needs a bound");
    }
    return new RangeQuery(field.getKey(), lower, upper);
  }

  private static Query prefix(final Object node) {
    final Map.Entry<String, Object> field = singleField(node, "prefix");
    final Object value = valueOf(field.getValue(), "prefix", orderedSet("value"));
    requireScalar(value, "prefix", field.getKey());
    return new PrefixQuery(field.getKey(), String.valueOf(value));
  }

  private static Query fuzzy(final Object node) {
    final Map.Entry<String, Object> field = singleField(node, "fuzzy");
    Object value = field.getValue();
    int maxEdits = FuzzyQuery.AUTO;
    if (value instanceof Map<?, ?>) {
      final Map<String, Object> options = asObject(value, "fuzzy");
      for (final String key : options.keySet()) {
        if (!key.equals("value") && !key.equals("fuzziness")) {
          throw new LeitaQueryException("[fuzzy] query does not support [" + key + "]");
        }
      }
      value = options.get("value");
      if (options.containsKey("fuzziness")) {
        maxEdits = parseFuzziness(options.get("fuzziness"));
      }
    }
    requireScalar(value, "fuzzy", field.getKey());
    return new FuzzyQuery(field.getKey(), String.valueOf(value), maxEdits);
  }

  private static int parseFuzziness(final Object value) {
    if (value instanceof String s && s.equalsIgnoreCase("AUTO")) {
      return FuzzyQuery.AUTO;
    }
    if (value instanceof Number n && n.intValue() >= 0 && n.intValue() <= 2) {
      return n.intValue();
    }
    throw new LeitaQueryException("[fuzzy] fuzziness must be 0, 1, 2 or AUTO, got [" + value + "]");
  }

  private static Query exists(final Object node) {
    final Map<String, Object> body = asObject(node, "exists");
    if (!(body.get("field") instanceof String field) || body.size() != 1) {
      throw new LeitaQueryException("[exists] query needs a single [field]");
    }
    return new ExistsQuery(field);
  }

  private static Query bool(final Object node) {
    final Map<String, Object> body = asObject(node, "bool");
    List<Query> must = List.of();
    List<Query> should = List.of();
    List<Query> filter = List.of();
    List<Query> mustNot = List.of();
    int minimumShouldMatch = BoolQuery.DEFAULT_MINIMUM_SHOULD_MATCH;
    for (final Map.Entry<String, Object> entry : body.entrySet()) {
      switch (entry.getKey()) {
        case "must" -> must = clauses(entry.getValue());
        case "should" -> should = clauses(entry.getValue());
        case "filter" -> filter = clauses(entry.getValue());
        case "must_not" -> mustNot = clauses(entry.getValue());
        case "minimum_should_match" -> {
          if (!(entry.getValue() instanceof Number n) || n.intValue() < 0) {
            throw new LeitaQueryException("[minimum_should_match] must be a non-negative integer");
          }
          minimumShouldMatch = n.intValue();
        }
        default ->
            throw new LeitaQueryException("[bool] query does not support [" + entry.getKey() + "]");
      }
    }
    return new BoolQuery(must, should, filter, mustNot, minimumShouldMatch);
  }

  private static List<Query> clauses(final Object node) {
    final List<Query> out = new ArrayList<>();
    if (node instanceof List<?> list) {
      for (final Object element : list) {
        out.add(parse(element));
      }
    } else {
      out.add(parse(node));
    }
    return out;
  }

  private static Query constantScore(final Object node) {
    final Map<String, Object> body = asObject(node, "constant_score");
    if (!body.containsKey("filter")) {
      throw new LeitaQueryException("[constant_score] query needs a [filter]");
    }
    double boost = 1.0;
    for (final String key : body.keySet()) {
      if (!key.equals("filter") && !key.equals("boost")) {
        throw new LeitaQueryException("[constant_score] query does not support [" + key + "]");
      }
    }
    if (body.containsKey("boost")) {
      if (!(body.get("boost") instanceof Number n)) {
        throw new LeitaQueryException("[boost] must be a number");
      }
      boost = n.doubleValue();
    }
    return new ConstantScoreQuery(parse(body.get("filter")), boost);
  }
}
