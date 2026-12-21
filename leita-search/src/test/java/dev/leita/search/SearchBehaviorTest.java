package dev.leita.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.LeitaQueryException;
import dev.leita.core.Mapping;
import dev.leita.index.DocumentParser;
import dev.leita.index.MemoryIndex;
import dev.leita.search.agg.Aggregation;
import dev.leita.search.agg.AggregationResult;
import dev.leita.search.exec.IndexSearcher;
import dev.leita.search.query.BoolQuery;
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
import org.junit.jupiter.api.Test;

class SearchBehaviorTest {

  private static IndexSearcher searcher(
      final Mapping mapping, final Map<String, Map<String, Object>> docs) {
    final MemoryIndex index = new MemoryIndex();
    Mapping current = mapping;
    for (final Map.Entry<String, Map<String, Object>> doc : docs.entrySet()) {
      final DocumentParser.Result parsed =
          DocumentParser.parse(doc.getKey(), doc.getValue(), current);
      current = parsed.mapping();
      index.addDocument(parsed.document());
    }
    return new IndexSearcher(List.of(index.reader("seg")), current);
  }

  private static Mapping mapping() {
    return Mapping.EMPTY
        .with(FieldMapping.text("body", "standard"))
        .with(FieldMapping.text("title", "english"))
        .with(FieldMapping.of("tag", FieldType.KEYWORD))
        .with(FieldMapping.of("price", FieldType.DOUBLE))
        .with(FieldMapping.of("qty", FieldType.LONG));
  }

  private static Map<String, Map<String, Object>> docs() {
    final Map<String, Map<String, Object>> docs = new LinkedHashMap<>();
    docs.put("1", Map.of("body", "apple banana", "tag", "fruit", "price", 1.5, "qty", 3));
    docs.put("2", Map.of("body", "apple", "tag", "fruit", "price", 2.5, "qty", 8));
    docs.put("3", Map.of("body", "cherry cherry apple pie", "tag", "dessert", "qty", 1));
    docs.put("4", Map.of("title", "The Running Dogs", "body", "quick brown fox"));
    return docs;
  }

  private static List<String> ids(final SearchResponse response) {
    return response.hits().stream().map(SearchResponse.Hit::id).toList();
  }

  @Test
  void bm25_scores_match_a_hand_computation() {
    final IndexSearcher searcher =
        searcher(
            mapping(), Map.of("1", Map.of("body", "apple banana"), "2", Map.of("body", "apple")));
    final SearchResponse response =
        searcher.search(SearchRequest.of(new TermQuery("body", "apple")));
    // N = 2, df = 2: idf = ln(1 + 0.5 / 2.5); average length 1.5; k1 = 1.2, b = 0.75
    final double idf = Math.log(1 + 0.5 / 2.5);
    final double longer = idf * 1 / (1 + 1.2 * (1 - 0.75 + 0.75 * 2 / 1.5));
    final double shorter = idf * 1 / (1 + 1.2 * (1 - 0.75 + 0.75 * 1 / 1.5));
    assertThat(ids(response)).containsExactly("2", "1");
    assertThat(response.hits().get(0).score()).isCloseTo(shorter, within(1e-12));
    assertThat(response.hits().get(1).score()).isCloseTo(longer, within(1e-12));
  }

  @Test
  void a_rarer_term_scores_higher_than_a_common_one_and_term_frequency_saturates() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    final double common =
        searcher.search(SearchRequest.of(new TermQuery("body", "apple"))).hits().get(0).score();
    final double rare =
        searcher.search(SearchRequest.of(new TermQuery("body", "pie"))).hits().get(0).score();
    assertThat(rare).isGreaterThan(common);
    final SearchResponse cherry =
        searcher.search(SearchRequest.of(new TermQuery("body", "cherry")));
    assertThat(cherry.hits().get(0).score()).isLessThan(2 * rare);
  }

  @Test
  void ties_are_broken_by_document_id() {
    final IndexSearcher searcher =
        searcher(
            mapping(),
            Map.of(
                "b",
                Map.of("body", "same words"),
                "a",
                Map.of("body", "same words"),
                "c",
                Map.of("body", "same words")));
    assertThat(ids(searcher.search(SearchRequest.of(new MatchQuery("body", "same")))))
        .containsExactly("a", "b", "c");
  }

  @Test
  void filters_do_not_change_scores_and_must_not_excludes() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    final Query plain = new MatchQuery("body", "apple");
    final double base = searcher.search(SearchRequest.of(plain)).hits().get(0).score();
    final BoolQuery filtered =
        new BoolQuery(
            List.of(plain), List.of(), List.of(new TermQuery("tag", "fruit")), List.of(), -1);
    final SearchResponse response = searcher.search(SearchRequest.of(filtered));
    assertThat(response.hits().get(0).score()).isEqualTo(base);
    assertThat(ids(response)).containsExactlyInAnyOrder("1", "2");
    final BoolQuery excluded =
        new BoolQuery(
            List.of(plain), List.of(), List.of(), List.of(new TermQuery("tag", "fruit")), -1);
    assertThat(ids(searcher.search(SearchRequest.of(excluded)))).containsExactly("3");
  }

  @Test
  void an_empty_bool_matches_everything_and_a_lone_must_not_subtracts_from_everything() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    final BoolQuery empty = new BoolQuery(List.of(), List.of(), List.of(), List.of(), -1);
    assertThat(searcher.search(SearchRequest.of(empty)).totalHits()).isEqualTo(4);
    final BoolQuery negative =
        new BoolQuery(List.of(), List.of(), List.of(), List.of(new TermQuery("tag", "fruit")), -1);
    assertThat(ids(searcher.search(SearchRequest.of(negative)))).containsExactly("3", "4");
  }

  @Test
  void minimum_should_match_counts_matching_clauses() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    final List<Query> shoulds =
        List.of(
            new TermQuery("body", "apple"),
            new TermQuery("body", "banana"),
            new TermQuery("body", "pie"));
    final long atLeastTwo =
        searcher
            .search(SearchRequest.of(new BoolQuery(List.of(), shoulds, List.of(), List.of(), 2)))
            .totalHits();
    final long atLeastOne =
        searcher
            .search(SearchRequest.of(new BoolQuery(List.of(), shoulds, List.of(), List.of(), 1)))
            .totalHits();
    final long impossible =
        searcher
            .search(SearchRequest.of(new BoolQuery(List.of(), shoulds, List.of(), List.of(), 4)))
            .totalHits();
    assertThat(atLeastOne).isEqualTo(3);
    assertThat(atLeastTwo).isEqualTo(2);
    assertThat(impossible).isZero();
  }

  @Test
  void match_with_and_requires_every_term_and_stop_words_only_match_nothing() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    assertThat(
            ids(
                searcher.search(
                    SearchRequest.of(
                        new MatchQuery("body", "apple banana", MatchQuery.Operator.AND)))))
        .containsExactly("1");
    assertThat(searcher.search(SearchRequest.of(new MatchQuery("title", "the of and"))).totalHits())
        .isZero();
  }

  @Test
  void phrases_need_consecutive_positions_and_respect_stop_word_gaps() {
    final IndexSearcher searcher =
        searcher(
            mapping(),
            Map.of(
                "1", Map.of("title", "dogs in the park"),
                "2", Map.of("title", "park of dogs"),
                "3", Map.of("title", "dogs park")));
    assertThat(ids(searcher.search(SearchRequest.of(new PhraseQuery("title", "dogs park")))))
        .containsExactly("3");
    assertThat(ids(searcher.search(SearchRequest.of(new PhraseQuery("title", "dogs in the park")))))
        .containsExactly("1");
    // "dogs park" does not match "dogs in the park": the removed stop words still occupy positions
    assertThat(ids(searcher.search(SearchRequest.of(new PhraseQuery("title", "park of dogs")))))
        .containsExactly("2");
    assertThat(searcher.search(SearchRequest.of(new PhraseQuery("title", "park dogs"))).totalHits())
        .isZero();
  }

  @Test
  void values_of_a_multi_valued_text_field_never_form_a_phrase_together() {
    final IndexSearcher searcher =
        searcher(mapping(), Map.of("1", Map.of("body", List.of("red apple", "green pear"))));
    assertThat(
            searcher.search(SearchRequest.of(new PhraseQuery("body", "apple green"))).totalHits())
        .isZero();
    assertThat(searcher.search(SearchRequest.of(new PhraseQuery("body", "green pear"))).totalHits())
        .isEqualTo(1);
  }

  @Test
  void prefix_fuzzy_range_exists_and_terms_queries_match_as_documented() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    assertThat(ids(searcher.search(SearchRequest.of(new PrefixQuery("body", "ch")))))
        .containsExactly("3");
    assertThat(ids(searcher.search(SearchRequest.of(new FuzzyQuery("body", "aple", 1)))))
        .containsExactlyInAnyOrder("1", "2", "3");
    assertThat(searcher.search(SearchRequest.of(new FuzzyQuery("body", "aple", 0))).totalHits())
        .isZero();
    assertThat(
            ids(
                searcher.search(
                    SearchRequest.of(
                        new RangeQuery(
                            "price",
                            new RangeQuery.Bound(1.5, false),
                            new RangeQuery.Bound(2.5, true))))))
        .containsExactly("2");
    assertThat(ids(searcher.search(SearchRequest.of(new ExistsQuery("price")))))
        .containsExactlyInAnyOrder("1", "2");
    assertThat(
            ids(
                searcher.search(
                    SearchRequest.of(new TermsQuery("tag", List.of("dessert", "absent"))))))
        .containsExactly("3");
    final SearchResponse terms =
        searcher.search(SearchRequest.of(new TermsQuery("tag", List.of("fruit"))));
    assertThat(terms.hits()).allSatisfy(hit -> assertThat(hit.score()).isEqualTo(1.0));
  }

  @Test
  void queries_on_unmapped_fields_match_nothing() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    for (final Query query :
        List.<Query>of(
            new TermQuery("ghost", "x"),
            new MatchQuery("ghost", "x"),
            new PhraseQuery("ghost", "x y"),
            new ExistsQuery("ghost"),
            new PrefixQuery("ghost", "x"),
            new RangeQuery("ghost", new RangeQuery.Bound(1, true), null))) {
      assertThat(searcher.search(SearchRequest.of(query)).totalHits()).as("%s", query).isZero();
    }
  }

  @Test
  void type_errors_in_queries_are_reported_as_query_exceptions() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    assertThatThrownBy(() -> searcher.search(SearchRequest.of(new TermQuery("qty", "abc"))))
        .isInstanceOf(LeitaQueryException.class)
        .hasMessageContaining("qty");
    assertThatThrownBy(
            () ->
                searcher.search(
                    SearchRequest.of(
                        new RangeQuery("body", new RangeQuery.Bound("a", true), null))))
        .isInstanceOf(LeitaQueryException.class)
        .hasMessageContaining("text field");
    assertThatThrownBy(() -> searcher.search(SearchRequest.of(new PrefixQuery("price", "1"))))
        .isInstanceOf(LeitaQueryException.class);
    assertThatThrownBy(() -> searcher.search(SearchRequest.of(new FuzzyQuery("qty", "1", 1))))
        .isInstanceOf(LeitaQueryException.class);
    assertThatThrownBy(
            () ->
                searcher.search(
                    SearchRequest.of(
                        new RangeQuery("qty", new RangeQuery.Bound("many", true), null))))
        .isInstanceOf(LeitaQueryException.class);
  }

  @Test
  void numeric_ranges_accept_fractional_bounds_on_integer_fields() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    final RangeQuery range =
        new RangeQuery("qty", new RangeQuery.Bound(1.5, true), new RangeQuery.Bound(7.9, true));
    assertThat(ids(searcher.search(SearchRequest.of(range)))).containsExactly("1");
  }

  @Test
  void sorting_orders_by_field_puts_missing_values_last_and_rejects_bad_fields() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    final SearchRequest ascending =
        SearchRequest.matchAll().withSort(List.of(new SortSpec("price", true)));
    assertThat(ids(searcher.search(ascending))).containsExactly("1", "2", "3", "4");
    final SearchRequest descending =
        SearchRequest.matchAll().withSort(List.of(new SortSpec("price", false)));
    assertThat(ids(searcher.search(descending))).containsExactly("2", "1", "3", "4");
    final SearchResponse withValues = searcher.search(descending);
    assertThat(withValues.hits().get(0).sortValues()).containsExactly(2.5);
    assertThat(withValues.hits().get(3).sortValues()).containsExactly((Object) null);
    final SearchRequest byTag =
        SearchRequest.matchAll()
            .withSort(List.of(new SortSpec("tag", true), new SortSpec(SortSpec.ID, false)));
    assertThat(ids(searcher.search(byTag))).containsExactly("3", "2", "1", "4");

    assertThatThrownBy(
            () ->
                searcher.search(
                    SearchRequest.matchAll().withSort(List.of(new SortSpec("ghost", true)))))
        .isInstanceOf(LeitaQueryException.class)
        .hasMessageContaining("ghost");
    assertThatThrownBy(
            () ->
                searcher.search(
                    SearchRequest.matchAll().withSort(List.of(new SortSpec("body", true)))))
        .isInstanceOf(LeitaQueryException.class)
        .hasMessageContaining("text field");
  }

  @Test
  void paging_returns_the_requested_window_and_rejects_invalid_ones() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    final SearchRequest base =
        SearchRequest.matchAll().withSort(List.of(new SortSpec(SortSpec.ID, true)));
    assertThat(ids(searcher.search(base.withPage(1, 2)))).containsExactly("2", "3");
    assertThat(ids(searcher.search(base.withPage(3, 10)))).containsExactly("4");
    assertThat(searcher.search(base.withPage(10, 5)).hits()).isEmpty();
    final SearchResponse countOnly = searcher.search(base.withPage(0, 0));
    assertThat(countOnly.hits()).isEmpty();
    assertThat(countOnly.totalHits()).isEqualTo(4);
    assertThatThrownBy(() -> searcher.search(base.withPage(-1, 5)))
        .isInstanceOf(LeitaQueryException.class);
    assertThatThrownBy(() -> searcher.search(base.withPage(0, -5)))
        .isInstanceOf(LeitaQueryException.class);
    assertThatThrownBy(() -> searcher.search(base.withPage(90_000, 20_000)))
        .isInstanceOf(LeitaQueryException.class);
  }

  @Test
  void aggregations_report_buckets_and_reject_unusable_fields() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    final Map<String, Aggregation> aggregations = new LinkedHashMap<>();
    aggregations.put("tags", new Aggregation.TermsAggregation("tag", 1));
    aggregations.put("qty", new Aggregation.StatsAggregation("qty"));
    aggregations.put("buckets", new Aggregation.HistogramAggregation("qty", 5, 0));
    final SearchResponse response =
        searcher.search(SearchRequest.matchAll().withAggregations(aggregations));
    final AggregationResult.TermsResult tags =
        (AggregationResult.TermsResult) response.aggregations().get("tags");
    assertThat(tags.buckets())
        .singleElement()
        .satisfies(
            b -> {
              assertThat(b.key()).isEqualTo("fruit");
              assertThat(b.docCount()).isEqualTo(2);
            });
    assertThat(tags.sumOtherDocCount()).isEqualTo(1);
    final AggregationResult.StatsResult stats =
        (AggregationResult.StatsResult) response.aggregations().get("qty");
    assertThat(stats.count()).isEqualTo(3);
    assertThat(stats.min()).isEqualTo(1.0);
    assertThat(stats.max()).isEqualTo(8.0);
    assertThat(stats.avg()).isCloseTo(4.0, within(1e-12));
    final AggregationResult.HistogramResult histogram =
        (AggregationResult.HistogramResult) response.aggregations().get("buckets");
    assertThat(histogram.buckets())
        .extracting(AggregationResult.Bucket::key)
        .containsExactly(0L, 5L);

    for (final Aggregation invalid :
        List.<Aggregation>of(
            new Aggregation.TermsAggregation("body", 5),
            new Aggregation.TermsAggregation("ghost", 5),
            new Aggregation.StatsAggregation("tag"),
            new Aggregation.HistogramAggregation("qty", 0, 0),
            new Aggregation.TermsAggregation("tag", 0))) {
      assertThatThrownBy(
              () ->
                  searcher.search(SearchRequest.matchAll().withAggregations(Map.of("x", invalid))))
          .as("%s", invalid)
          .isInstanceOf(LeitaQueryException.class);
    }
  }

  @Test
  void an_empty_index_answers_every_request_without_error() {
    final IndexSearcher searcher = new IndexSearcher(List.of(), mapping());
    final SearchResponse response =
        searcher.search(
            SearchRequest.matchAll()
                .withAggregations(Map.of("s", new Aggregation.StatsAggregation("qty"))));
    assertThat(response.totalHits()).isZero();
    final AggregationResult.StatsResult stats =
        (AggregationResult.StatsResult) response.aggregations().get("s");
    assertThat(stats.count()).isZero();
    assertThat(stats.min()).isNull();
  }

  @Test
  void highlighting_wraps_the_matched_terms_in_the_configured_tags() {
    final IndexSearcher searcher =
        searcher(
            mapping(),
            Map.of("1", Map.of("body", "The quick brown fox jumps over the lazy dog", "tag", "x")));
    final SearchRequest request =
        SearchRequest.of(new MatchQuery("body", "fox DOG"))
            .withHighlight(new HighlightSpec(List.of("body"), "<b>", "</b>", 150));
    final SearchResponse response = searcher.search(request);
    assertThat(response.hits().get(0).highlight().get("body"))
        .containsExactly("The quick brown <b>fox</b> jumps over the lazy <b>dog</b>");
  }

  @Test
  void highlighting_works_for_phrases_prefixes_and_stemmed_fields_and_skips_unmatched_fields() {
    final IndexSearcher searcher =
        searcher(
            mapping(),
            Map.of("1", Map.of("title", "Dogs were running home", "body", "nothing here")));
    final SearchResponse stemmed =
        searcher.search(
            SearchRequest.of(new MatchQuery("title", "run"))
                .withHighlight(HighlightSpec.of("title", "body")));
    assertThat(stemmed.hits().get(0).highlight()).containsOnlyKeys("title");
    assertThat(stemmed.hits().get(0).highlight().get("title"))
        .containsExactly("Dogs were <em>running</em> home");
    final SearchResponse prefix =
        searcher.search(
            SearchRequest.of(new PrefixQuery("body", "noth"))
                .withHighlight(HighlightSpec.of("body")));
    assertThat(prefix.hits().get(0).highlight().get("body"))
        .containsExactly("<em>nothing</em> here");
  }

  @Test
  void long_values_are_cut_to_a_window_around_the_first_match() {
    final String filler = "lorem ipsum dolor sit amet ".repeat(40);
    final IndexSearcher searcher =
        searcher(mapping(), Map.of("1", Map.of("body", filler + "needle " + filler)));
    final SearchResponse response =
        searcher.search(
            SearchRequest.of(new TermQuery("body", "needle"))
                .withHighlight(new HighlightSpec(List.of("body"), "[", "]", 60)));
    final String fragment = response.hits().get(0).highlight().get("body").get(0);
    assertThat(fragment).contains("[needle]").hasSizeLessThan(200);
  }

  @Test
  void source_can_be_left_out_of_the_response() {
    final IndexSearcher searcher = searcher(mapping(), docs());
    final SearchRequest request =
        new SearchRequest(new MatchAllQuery(), 0, 10, List.of(), Map.of(), null, false);
    assertThat(searcher.search(request).hits())
        .allSatisfy(hit -> assertThat(hit.source()).isNull());
    assertThat(searcher.search(SearchRequest.matchAll()).hits())
        .allSatisfy(hit -> assertThat(hit.source()).isNotNull());
  }

  @Test
  void many_matching_documents_are_all_counted_even_beyond_the_requested_window() {
    final Map<String, Map<String, Object>> many = new LinkedHashMap<>();
    for (int i = 0; i < 500; i++) {
      many.put("d" + i, Map.of("body", "common word " + i, "qty", i));
    }
    final IndexSearcher searcher = searcher(mapping(), many);
    final SearchResponse response =
        searcher.search(SearchRequest.of(new MatchQuery("body", "common")).withPage(0, 3));
    assertThat(response.totalHits()).isEqualTo(500);
    assertThat(response.hits()).hasSize(3);
    final List<String> all = new ArrayList<>();
    for (int from = 0; from < 500; from += 100) {
      all.addAll(
          ids(
              searcher.search(
                  SearchRequest.of(new MatchQuery("body", "common")).withPage(from, 100))));
    }
    assertThat(all).doesNotHaveDuplicates().hasSize(500);
  }
}
