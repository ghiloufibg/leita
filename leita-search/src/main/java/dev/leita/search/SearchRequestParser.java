package dev.leita.search;

import dev.leita.core.LeitaQueryException;
import dev.leita.search.agg.Aggregation;
import dev.leita.search.agg.Aggregation.HistogramAggregation;
import dev.leita.search.agg.Aggregation.RangeAggregation;
import dev.leita.search.agg.Aggregation.StatsAggregation;
import dev.leita.search.agg.Aggregation.TermsAggregation;
import dev.leita.search.query.MatchAllQuery;
import dev.leita.search.query.Query;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Parses the body of a search request (query, paging, sort, aggregations, highlight). */
public final class SearchRequestParser {

  private static final Set<String> KNOWN_KEYS =
      Set.of(
          "query",
          "from",
          "size",
          "sort",
          "aggs",
          "aggregations",
          "highlight",
          "_source",
          "track_total_hits",
          "timeout");

  private SearchRequestParser() {}

  public static SearchRequest parse(final Map<String, Object> body) {
    for (final String key : body.keySet()) {
      if (!KNOWN_KEYS.contains(key)) {
        throw new LeitaQueryException("unknown search request field [" + key + "]");
      }
    }
    final Query query =
        body.containsKey("query") ? QueryDsl.parse(body.get("query")) : new MatchAllQuery();
    final int from = integer(body.get("from"), "from", 0);
    final int size = integer(body.get("size"), "size", SearchRequest.DEFAULT_SIZE);
    final List<SortSpec> sort = body.containsKey("sort") ? sort(body.get("sort")) : List.of();
    final Object aggs = body.containsKey("aggs") ? body.get("aggs") : body.get("aggregations");
    final Map<String, Aggregation> aggregations = aggs == null ? Map.of() : aggregations(aggs);
    final HighlightSpec highlight =
        body.containsKey("highlight") ? highlight(body.get("highlight")) : null;
    final boolean fetchSource = !Boolean.FALSE.equals(body.get("_source"));
    return new SearchRequest(query, from, size, sort, aggregations, highlight, fetchSource);
  }

  private static int integer(final Object value, final String name, final int fallback) {
    if (value == null) {
      return fallback;
    }
    if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
      return n.intValue();
    }
    throw new LeitaQueryException("[" + name + "] must be an integer");
  }

  private static double number(final Object value, final String name) {
    if (value instanceof Number n) {
      return n.doubleValue();
    }
    throw new LeitaQueryException("[" + name + "] must be a number");
  }

  private static List<SortSpec> sort(final Object node) {
    final List<Object> elements =
        node instanceof List<?> list ? new ArrayList<>(list) : List.of(node);
    final List<SortSpec> specs = new ArrayList<>();
    for (final Object element : elements) {
      if (element instanceof String field) {
        specs.add(new SortSpec(field, !field.equals(SortSpec.SCORE)));
      } else if (element instanceof Map<?, ?>) {
        final Map<String, Object> body = QueryDsl.asObject(element, "sort");
        if (body.size() != 1) {
          throw new LeitaQueryException("a sort clause must name exactly one field");
        }
        final Map.Entry<String, Object> entry = body.entrySet().iterator().next();
        final Object order =
            entry.getValue() instanceof Map<?, ?>
                ? QueryDsl.asObject(entry.getValue(), "sort").get("order")
                : entry.getValue();
        specs.add(new SortSpec(entry.getKey(), ascending(order)));
      } else {
        throw new LeitaQueryException("a sort clause must be a field name or an object");
      }
    }
    return specs;
  }

  private static boolean ascending(final Object order) {
    if ("asc".equals(order)) {
      return true;
    }
    if ("desc".equals(order)) {
      return false;
    }
    throw new LeitaQueryException("sort order must be [asc] or [desc], got [" + order + "]");
  }

  private static Map<String, Aggregation> aggregations(final Object node) {
    final Map<String, Object> body = QueryDsl.asObject(node, "aggs");
    final Map<String, Aggregation> out = new LinkedHashMap<>();
    for (final Map.Entry<String, Object> entry : body.entrySet()) {
      final Map<String, Object> spec = QueryDsl.asObject(entry.getValue(), entry.getKey());
      if (spec.containsKey("aggs") || spec.containsKey("aggregations")) {
        throw new LeitaQueryException("sub-aggregations are not supported");
      }
      if (spec.size() != 1) {
        throw new LeitaQueryException(
            "aggregation [" + entry.getKey() + "] must have exactly one type");
      }
      final Map.Entry<String, Object> typeEntry = spec.entrySet().iterator().next();
      out.put(entry.getKey(), aggregation(typeEntry.getKey(), typeEntry.getValue()));
    }
    return out;
  }

  private static Aggregation aggregation(final String type, final Object node) {
    final Map<String, Object> body = QueryDsl.asObject(node, type);
    if (!(body.get("field") instanceof String field)) {
      throw new LeitaQueryException("[" + type + "] aggregation needs a [field]");
    }
    return switch (type) {
      case "terms" ->
          new TermsAggregation(
              field, integer(body.get("size"), "size", TermsAggregation.DEFAULT_SIZE));
      case "range" -> new RangeAggregation(field, ranges(body.get("ranges")));
      case "histogram" -> {
        if (!body.containsKey("interval")) {
          throw new LeitaQueryException("[histogram] aggregation needs an [interval]");
        }
        yield new HistogramAggregation(
            field,
            number(body.get("interval"), "interval"),
            body.containsKey("offset") ? number(body.get("offset"), "offset") : 0);
      }
      case "stats" -> new StatsAggregation(field);
      default -> throw new LeitaQueryException("unknown aggregation type [" + type + "]");
    };
  }

  private static List<RangeAggregation.Range> ranges(final Object node) {
    if (!(node instanceof List<?> list) || list.isEmpty()) {
      throw new LeitaQueryException("[range] aggregation needs a non-empty [ranges] array");
    }
    final List<RangeAggregation.Range> out = new ArrayList<>();
    for (final Object element : list) {
      final Map<String, Object> range = QueryDsl.asObject(element, "ranges");
      out.add(
          new RangeAggregation.Range(
              range.get("key") == null ? null : String.valueOf(range.get("key")),
              range.get("from") == null ? null : number(range.get("from"), "from"),
              range.get("to") == null ? null : number(range.get("to"), "to")));
    }
    return out;
  }

  private static HighlightSpec highlight(final Object node) {
    final Map<String, Object> body = QueryDsl.asObject(node, "highlight");
    final Map<String, Object> fields = QueryDsl.asObject(body.get("fields"), "fields");
    return new HighlightSpec(
        List.copyOf(fields.keySet()),
        tag(body.get("pre_tags"), "<em>"),
        tag(body.get("post_tags"), "</em>"),
        integer(body.get("fragment_size"), "fragment_size", HighlightSpec.DEFAULT_FRAGMENT_SIZE));
  }

  private static String tag(final Object value, final String fallback) {
    if (value instanceof List<?> list && !list.isEmpty()) {
      return String.valueOf(list.get(0));
    }
    return fallback;
  }
}
