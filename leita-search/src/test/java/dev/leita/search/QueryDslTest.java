package dev.leita.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.leita.core.LeitaQueryException;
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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QueryDslTest {

  @Test
  void every_query_type_is_parsed() {
    assertThat(QueryDsl.parse(Map.of("match_all", Map.of()))).isEqualTo(new MatchAllQuery());
    assertThat(QueryDsl.parse(Map.of("term", Map.of("tag", "red"))))
        .isEqualTo(new TermQuery("tag", "red"));
    assertThat(QueryDsl.parse(Map.of("term", Map.of("tag", Map.of("value", "red")))))
        .isEqualTo(new TermQuery("tag", "red"));
    assertThat(QueryDsl.parse(Map.of("terms", Map.of("tag", List.of("a", "b")))))
        .isEqualTo(new TermsQuery("tag", List.of("a", "b")));
    assertThat(QueryDsl.parse(Map.of("match", Map.of("body", "hello world"))))
        .isEqualTo(new MatchQuery("body", "hello world", MatchQuery.Operator.OR));
    assertThat(
            QueryDsl.parse(
                Map.of("match", Map.of("body", Map.of("query", "x y", "operator", "AND")))))
        .isEqualTo(new MatchQuery("body", "x y", MatchQuery.Operator.AND));
    assertThat(QueryDsl.parse(Map.of("match_phrase", Map.of("body", "exact words"))))
        .isEqualTo(new PhraseQuery("body", "exact words"));
    assertThat(QueryDsl.parse(Map.of("prefix", Map.of("tag", Map.of("value", "re")))))
        .isEqualTo(new PrefixQuery("tag", "re"));
    assertThat(
            QueryDsl.parse(
                Map.of("fuzzy", Map.of("body", Map.of("value", "helo", "fuzziness", 1)))))
        .isEqualTo(new FuzzyQuery("body", "helo", 1));
    assertThat(QueryDsl.parse(Map.of("fuzzy", Map.of("body", "helo"))))
        .isEqualTo(new FuzzyQuery("body", "helo", FuzzyQuery.AUTO));
    assertThat(QueryDsl.parse(Map.of("exists", Map.of("field", "price"))))
        .isEqualTo(new ExistsQuery("price"));
    assertThat(QueryDsl.parse(Map.of("range", Map.of("price", Map.of("gte", 1, "lt", 9)))))
        .isEqualTo(
            new RangeQuery("price", new RangeQuery.Bound(1, true), new RangeQuery.Bound(9, false)));
    assertThat(
            QueryDsl.parse(
                Map.of(
                    "constant_score", Map.of("filter", Map.of("match_all", Map.of()), "boost", 2))))
        .isEqualTo(new ConstantScoreQuery(new MatchAllQuery(), 2.0));
  }

  @Test
  void bool_accepts_single_clauses_and_lists_in_every_section() {
    final Query query =
        QueryDsl.parse(
            Map.of(
                "bool",
                Map.of(
                    "must", Map.of("term", Map.of("a", 1)),
                    "should",
                        List.of(Map.of("term", Map.of("b", 2)), Map.of("term", Map.of("c", 3))),
                    "filter", List.of(Map.of("exists", Map.of("field", "d"))),
                    "must_not", Map.of("term", Map.of("e", 5)),
                    "minimum_should_match", 1)));
    final BoolQuery bool = (BoolQuery) query;
    assertThat(bool.must()).hasSize(1);
    assertThat(bool.should()).hasSize(2);
    assertThat(bool.filter()).hasSize(1);
    assertThat(bool.mustNot()).hasSize(1);
    assertThat(bool.minimumShouldMatch()).isEqualTo(1);
  }

  private static void assertRejected(final Object query, final String messagePart) {
    assertThatThrownBy(() -> QueryDsl.parse(query))
        .isInstanceOf(LeitaQueryException.class)
        .hasMessageContaining(messagePart);
  }

  @Test
  void malformed_queries_are_rejected_with_a_clear_message() {
    assertRejected("not an object", "must be an object");
    assertRejected(Map.of(), "exactly one type");
    assertRejected(Map.of("match_all", Map.of(), "term", Map.of("a", 1)), "exactly one type");
    assertRejected(Map.of("wildcard", Map.of("a", "b*")), "unknown query type [wildcard]");
    assertRejected(Map.of("term", Map.of()), "exactly one field");
    assertRejected(Map.of("term", Map.of("a", 1, "b", 2)), "exactly one field");
    assertRejected(Map.of("term", Map.of("a", List.of(1, 2))), "single value");
    assertRejected(Map.of("terms", Map.of("a", "not a list")), "needs an array");
    assertRejected(
        Map.of("match", Map.of("a", Map.of("query", "x", "analyzer", "y"))),
        "does not support [analyzer]");
    assertRejected(
        Map.of("match", Map.of("a", Map.of("query", "x", "operator", "xor"))), "operator");
    assertRejected(Map.of("range", Map.of("a", Map.of())), "needs a bound");
    assertRejected(
        Map.of("range", Map.of("a", Map.of("between", 3))), "does not support [between]");
    assertRejected(Map.of("fuzzy", Map.of("a", Map.of("value", "x", "fuzziness", 5))), "fuzziness");
    assertRejected(Map.of("exists", Map.of("field", 1)), "single [field]");
    assertRejected(Map.of("bool", Map.of("maybe", List.of())), "does not support [maybe]");
    assertRejected(Map.of("bool", Map.of("minimum_should_match", "two")), "minimum_should_match");
    assertRejected(
        Map.of("bool", Map.of("must", List.of(Map.of("nope", Map.of())))),
        "unknown query type [nope]");
    assertRejected(Map.of("constant_score", Map.of("boost", 1)), "needs a [filter]");
    assertRejected(
        Map.of("constant_score", Map.of("filter", Map.of("match_all", Map.of()), "x", 1)),
        "does not support [x]");
  }

  @Test
  void a_full_search_request_is_parsed() {
    final SearchRequest request =
        SearchRequestParser.parse(
            Map.of(
                "query", Map.of("match", Map.of("body", "hello")),
                "from", 5,
                "size", 20,
                "sort",
                    List.of(
                        "price",
                        Map.of("qty", "desc"),
                        Map.of("created", Map.of("order", "asc")),
                        "_score"),
                "aggs",
                    Map.of(
                        "by_tag", Map.of("terms", Map.of("field", "tag", "size", 3)),
                        "prices",
                            Map.of(
                                "range",
                                Map.of(
                                    "field",
                                    "price",
                                    "ranges",
                                    List.of(
                                        Map.of("to", 10), Map.of("from", 10, "key", "pricey")))),
                        "hist",
                            Map.of("histogram", Map.of("field", "qty", "interval", 5, "offset", 1)),
                        "stats", Map.of("stats", Map.of("field", "qty"))),
                "highlight",
                    Map.of(
                        "fields",
                        Map.of("body", Map.of()),
                        "pre_tags",
                        List.of("<b>"),
                        "post_tags",
                        List.of("</b>")),
                "_source", false));
    assertThat(request.from()).isEqualTo(5);
    assertThat(request.size()).isEqualTo(20);
    assertThat(request.sort())
        .containsExactly(
            new SortSpec("price", true),
            new SortSpec("qty", false),
            new SortSpec("created", true),
            new SortSpec("_score", false));
    assertThat(request.aggregations()).hasSize(4);
    assertThat(request.aggregations().get("by_tag"))
        .isEqualTo(new Aggregation.TermsAggregation("tag", 3));
    assertThat(request.aggregations().get("hist"))
        .isEqualTo(new Aggregation.HistogramAggregation("qty", 5, 1));
    assertThat(request.highlight().preTag()).isEqualTo("<b>");
    assertThat(request.fetchSource()).isFalse();
  }

  @Test
  void a_request_without_query_matches_everything_with_default_paging() {
    final SearchRequest request = SearchRequestParser.parse(Map.of());
    assertThat(request.query()).isEqualTo(new MatchAllQuery());
    assertThat(request.from()).isZero();
    assertThat(request.size()).isEqualTo(SearchRequest.DEFAULT_SIZE);
    assertThat(request.sort()).isEmpty();
    assertThat(request.fetchSource()).isTrue();
  }

  @Test
  void malformed_search_requests_are_rejected() {
    final List<Map<String, Object>> bad =
        List.of(
            Map.of("quary", Map.of()),
            Map.of("from", "five"),
            Map.of("size", 1.5),
            Map.of("sort", List.of(5)),
            Map.of("sort", List.of(Map.of("a", "asc", "b", "desc"))),
            Map.of("sort", List.of(Map.of("a", "sideways"))),
            Map.of("aggs", Map.of("x", Map.of("terms", Map.of("size", 3)))),
            Map.of("aggs", Map.of("x", Map.of("median", Map.of("field", "a")))),
            Map.of(
                "aggs",
                Map.of("x", Map.of("terms", Map.of("field", "a"), "stats", Map.of("field", "a")))),
            Map.of("aggs", Map.of("x", Map.of("terms", Map.of("field", "a"), "aggs", Map.of()))),
            Map.of("aggs", Map.of("x", Map.of("histogram", Map.of("field", "a")))),
            Map.of("aggs", Map.of("x", Map.of("range", Map.of("field", "a", "ranges", List.of())))),
            Map.of("highlight", Map.of("fields", "body")));
    for (final Map<String, Object> body : bad) {
      assertThatThrownBy(() -> SearchRequestParser.parse(body))
          .as("%s", body)
          .isInstanceOf(LeitaQueryException.class);
    }
  }
}
