package dev.leita.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.leita.core.FieldMapping;
import dev.leita.core.FieldType;
import dev.leita.core.IndexSettings;
import dev.leita.core.LeitaIndexException;
import dev.leita.core.LeitaMappingException;
import dev.leita.core.LeitaNotFoundException;
import dev.leita.core.LeitaQueryException;
import dev.leita.core.Mapping;
import dev.leita.search.SearchResponse;
import dev.leita.search.agg.AggregationResult;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineApiTest {

  @TempDir Path dir;

  private static IndexSettings manual() {
    return IndexSettings.defaults().withRefreshIntervalMillis(0);
  }

  @Test
  void indexes_are_created_listed_and_deleted() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      engine.createIndex("books", Mapping.EMPTY);
      engine.createIndex("films", Mapping.EMPTY);
      assertThat(engine.listIndexes()).containsExactly("books", "films");
      assertThat(engine.exists("books")).isTrue();
      engine.deleteIndex("books");
      assertThat(engine.listIndexes()).containsExactly("films");
      assertThat(dir.resolve("books")).doesNotExist();
      assertThatThrownBy(() -> engine.index("books")).isInstanceOf(LeitaNotFoundException.class);
      assertThatThrownBy(() -> engine.deleteIndex("books"))
          .isInstanceOf(LeitaNotFoundException.class);
    }
  }

  @Test
  void duplicate_and_invalid_index_names_are_rejected() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      engine.createIndex("books", Mapping.EMPTY);
      assertThatThrownBy(() -> engine.createIndex("books", Mapping.EMPTY))
          .isInstanceOf(LeitaIndexException.class)
          .hasMessageContaining("already exists");
      for (final String bad :
          new String[] {"", "Books", "_hidden", "a/b", "..", "has space", "x".repeat(300)}) {
        assertThatThrownBy(() -> engine.createIndex(bad, Mapping.EMPTY))
            .as("name [%s]", bad)
            .isInstanceOf(LeitaIndexException.class)
            .hasMessageContaining("invalid index name");
      }
    }
  }

  @Test
  void indexes_and_their_documents_survive_a_restart() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      final LeitaIndex books =
          engine.createIndex("books", Mapping.EMPTY.with(FieldMapping.of("year", FieldType.LONG)));
      books.index("1", Map.of("title", "Dune", "year", 1965));
      books.index("2", Map.of("title", "Emma", "year", 1815));
    }
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      final LeitaIndex books = engine.index("books");
      books.refresh();
      assertThat(books.get("1")).containsEntry("title", "Dune");
      assertThat(books.mapping().get("year").type()).isEqualTo(FieldType.LONG);
      assertThat(
              books.search(Map.of("query", Map.of("match", Map.of("title", "emma")))).totalHits())
          .isEqualTo(1);
    }
  }

  @Test
  void documents_can_be_indexed_updated_read_and_deleted() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      final LeitaIndex index = engine.createIndex("docs", Mapping.EMPTY);
      assertThat(
              index.index("a", Map.of("title", "first", "meta", Map.of("a", 1, "b", 2))).outcome())
          .isEqualTo(BulkResult.Outcome.CREATED);
      assertThat(index.index("a", Map.of("title", "second")).outcome())
          .isEqualTo(BulkResult.Outcome.UPDATED);
      assertThat(index.update("a", Map.of("extra", "more")).outcome())
          .isEqualTo(BulkResult.Outcome.UPDATED);
      assertThat(index.get("a")).containsEntry("title", "second").containsEntry("extra", "more");
      index.index("n", Map.of("meta", Map.of("a", 1, "b", 2)));
      index.update("n", Map.of("meta", Map.of("b", 20)));
      assertThat(index.get("n").get("meta")).isEqualTo(Map.of("a", 1L, "b", 20L));
      assertThat(index.delete("a").outcome()).isEqualTo(BulkResult.Outcome.DELETED);
      assertThat(index.delete("a").outcome()).isEqualTo(BulkResult.Outcome.NOT_FOUND);
      assertThatThrownBy(() -> index.get("a")).isInstanceOf(LeitaNotFoundException.class);
      assertThatThrownBy(() -> index.update("a", Map.of("x", 1)))
          .isInstanceOf(LeitaNotFoundException.class);
    }
  }

  @Test
  void an_index_without_an_id_gets_a_generated_one() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      final LeitaIndex index = engine.createIndex("docs", Mapping.EMPTY);
      final BulkResult first = index.index(null, Map.of("x", 1));
      final BulkResult second = index.index(null, Map.of("x", 2));
      assertThat(first.id()).isNotBlank().isNotEqualTo(second.id());
      assertThat(index.get(first.id())).containsEntry("x", 1L);
    }
  }

  @Test
  void bulk_reports_each_item_and_keeps_going_after_a_failure() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      final LeitaIndex index =
          engine.createIndex("docs", Mapping.EMPTY.with(FieldMapping.of("n", FieldType.LONG)));
      index.index("existing", Map.of("n", 1));
      final List<BulkResult> results =
          index.bulk(
              List.of(
                  BulkAction.index("a", Map.of("n", 2)),
                  BulkAction.index("b", Map.of("n", "not a number")),
                  BulkAction.update("missing", Map.of("n", 3)),
                  BulkAction.update("existing", Map.of("n", 4)),
                  BulkAction.delete("a"),
                  BulkAction.delete("never")));
      assertThat(results)
          .extracting(BulkResult::outcome)
          .containsExactly(
              BulkResult.Outcome.CREATED,
              BulkResult.Outcome.FAILED,
              BulkResult.Outcome.FAILED,
              BulkResult.Outcome.UPDATED,
              BulkResult.Outcome.DELETED,
              BulkResult.Outcome.NOT_FOUND);
      assertThat(results.get(1).error()).isInstanceOf(LeitaMappingException.class);
      assertThat(results.get(2).error()).isInstanceOf(LeitaNotFoundException.class);
      assertThat(index.get("existing")).containsEntry("n", 4L);
    }
  }

  @Test
  void single_writes_throw_the_underlying_error() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      final LeitaIndex index =
          engine.createIndex("docs", Mapping.EMPTY.with(FieldMapping.of("n", FieldType.LONG)));
      assertThatThrownBy(() -> index.index("a", Map.of("n", "text")))
          .isInstanceOf(LeitaMappingException.class);
    }
  }

  @Test
  void documents_larger_than_the_limit_are_rejected() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      final LeitaIndex index =
          engine.createIndex("small", Mapping.EMPTY, manual().withMaxDocumentBytes(1000));
      assertThatThrownBy(() -> index.index("big", Map.of("text", "x".repeat(5000))))
          .isInstanceOf(LeitaIndexException.class)
          .hasMessageContaining("larger than 1000");
      assertThat(index.index("ok", Map.of("text", "fine")).failed()).isFalse();
    }
  }

  @Test
  void search_requests_in_the_json_language_return_hits_aggregations_and_highlights() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      final LeitaIndex index = engine.createIndex("shop", Mapping.EMPTY);
      index.bulk(
          List.of(
              BulkAction.index("1", Map.of("name", "red apple", "kind", "fruit", "price", 1.0)),
              BulkAction.index("2", Map.of("name", "green apple", "kind", "fruit", "price", 2.0)),
              BulkAction.index("3", Map.of("name", "apple pie", "kind", "dessert", "price", 5.0))));
      index.refresh();
      final SearchResponse response =
          index.search(
              Map.of(
                  "query", Map.of("match", Map.of("name", "apple")),
                  "sort", List.of(Map.of("price", "desc")),
                  "size", 2,
                  "aggs", Map.of("kinds", Map.of("terms", Map.of("field", "kind.keyword"))),
                  "highlight", Map.of("fields", Map.of("name", Map.of()))));
      assertThat(response.totalHits()).isEqualTo(3);
      assertThat(response.hits()).extracting(SearchResponse.Hit::id).containsExactly("3", "2");
      assertThat(response.hits().get(0).highlight().get("name"))
          .containsExactly("<em>apple</em> pie");
      final AggregationResult.TermsResult kinds =
          (AggregationResult.TermsResult) response.aggregations().get("kinds");
      assertThat(kinds.buckets())
          .extracting(AggregationResult.Bucket::key)
          .containsExactly("fruit", "dessert");
    }
  }

  @Test
  void malformed_search_requests_raise_query_exceptions() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual())) {
      final LeitaIndex index = engine.createIndex("docs", Mapping.EMPTY);
      index.index("1", Map.of("title", "x"));
      index.refresh();
      assertThatThrownBy(() -> index.search(Map.of("query", Map.of("nope", Map.of()))))
          .isInstanceOf(LeitaQueryException.class);
      assertThatThrownBy(() -> index.search(Map.of("sort", List.of("ghost"))))
          .isInstanceOf(LeitaQueryException.class);
      assertThatThrownBy(
              () ->
                  index.search(
                      Map.of("aggs", Map.of("a", Map.of("terms", Map.of("field", "title"))))))
          .isInstanceOf(LeitaQueryException.class);
    }
  }

  @Test
  void refresh_flush_force_merge_and_stats_work_together() {
    try (LeitaEngine engine = LeitaEngine.open(dir, manual().withMergeFactor(1000))) {
      final LeitaIndex index = engine.createIndex("docs", Mapping.EMPTY);
      for (int i = 0; i < 30; i++) {
        index.index("d" + i, Map.of("n", i));
        if (i % 10 == 9) {
          index.refresh();
        }
      }
      index.delete("d0");
      index.refresh();
      assertThat(index.stats().segments()).isEqualTo(3);
      assertThat(index.stats().documents()).isEqualTo(29);
      assertThat(index.stats().deletedDocuments()).isEqualTo(1);
      index.forceMerge(1);
      index.flush();
      final IndexStats stats = index.stats();
      assertThat(stats.segments()).isEqualTo(1);
      assertThat(stats.deletedDocuments()).isZero();
      assertThat(stats.sizeBytes()).isPositive();
      assertThat(stats.commitGeneration()).isGreaterThan(1);
    }
  }
}
