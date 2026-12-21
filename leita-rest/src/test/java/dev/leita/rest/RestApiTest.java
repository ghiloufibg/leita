package dev.leita.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.leita.core.IndexSettings;
import dev.leita.engine.LeitaEngine;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RestApiTest {

  @TempDir Path dir;

  private final ObjectMapper json = new ObjectMapper();
  private final HttpClient client = HttpClient.newHttpClient();
  private LeitaEngine engine;
  private RestServer server;

  private record Reply(int status, String contentType, String text) {}

  @BeforeEach
  void start() {
    engine = LeitaEngine.open(dir, IndexSettings.defaults().withRefreshIntervalMillis(0));
    server =
        new RestServer(engine, IndexSettings.defaults().withRefreshIntervalMillis(0))
            .start("127.0.0.1", 0);
  }

  @AfterEach
  void stop() {
    server.close();
    engine.close();
  }

  private Reply call(final String method, final String path, final String body) throws Exception {
    final HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    if (body != null) {
      request.header("Content-Type", "application/json");
    }
    final HttpResponse<String> response =
        client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    return new Reply(
        response.statusCode(),
        response.headers().firstValue("content-type").orElse(""),
        response.body());
  }

  private Map<String, Object> map(final Reply reply) throws IOException {
    return json.readValue(reply.text(), new TypeReference<>() {});
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> obj(final Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> list(final Object value) {
    return (List<Map<String, Object>>) value;
  }

  private void createBooks() throws Exception {
    final Reply created =
        call(
            "PUT",
            "/books",
            """
            {"mappings": {"properties": {
               "title": {"type": "text", "analyzer": "english"},
               "author": {"type": "keyword"},
               "year": {"type": "long"},
               "added": {"type": "date"}}}}
            """);
    assertThat(created.status()).isEqualTo(200);
  }

  @Test
  void the_root_describes_the_server_and_every_reply_is_json() throws Exception {
    final Reply root = call("GET", "/", null);
    assertThat(root.status()).isEqualTo(200);
    assertThat(root.contentType()).contains("application/json");
    assertThat(map(root)).containsEntry("name", "leita");
  }

  @Test
  void an_index_is_created_described_listed_and_deleted() throws Exception {
    createBooks();
    final Map<String, Object> info = map(call("GET", "/books", null));
    final Map<String, Object> properties = obj(obj(info.get("mappings")).get("properties"));
    assertThat(obj(properties.get("title")))
        .containsEntry("type", "text")
        .containsEntry("analyzer", "english");
    assertThat(obj(properties.get("year"))).containsEntry("type", "long");
    assertThat(list(json.readValue(call("GET", "/_cat/indices", null).text(), List.class)))
        .extracting(m -> m.get("index"))
        .containsExactly("books");
    assertThat(call("DELETE", "/books", null).status()).isEqualTo(200);
    assertThat(call("GET", "/books", null).status()).isEqualTo(404);
  }

  @Test
  void creating_an_index_twice_or_with_bad_input_is_a_400_with_a_reason() throws Exception {
    createBooks();
    final Reply twice = call("PUT", "/books", null);
    assertThat(twice.status()).isEqualTo(400);
    assertThat(obj(map(twice).get("error"))).containsEntry("type", "index_exception");
    assertThat(obj(map(twice).get("error")).get("reason").toString()).contains("already exists");

    assertThat(call("PUT", "/Bad_Name", null).status()).isEqualTo(400);
    assertThat(
            call("PUT", "/x1", "{\"mappings\": {\"properties\": {\"f\": {\"type\": \"blob\"}}}}")
                .status())
        .isEqualTo(400);
    assertThat(
            call(
                    "PUT",
                    "/x2",
                    "{\"mappings\": {\"properties\": {\"f\": {\"analyzer\": \"english\"}}}}")
                .status())
        .isEqualTo(400);
    assertThat(
            call(
                    "PUT",
                    "/x3",
                    "{\"mappings\": {\"properties\": {\"f\": {\"type\": \"text\", \"analyzer\": \"klingon\"}}}}")
                .status())
        .isEqualTo(400);
    assertThat(call("PUT", "/x4", "{\"settings\": {\"bogus\": 1}}").status()).isEqualTo(400);
    assertThat(call("PUT", "/x5", "{not json").status()).isEqualTo(400);
  }

  @Test
  void documents_can_be_indexed_fetched_updated_and_deleted() throws Exception {
    createBooks();
    final Reply created =
        call(
            "PUT",
            "/books/_doc/1",
            "{\"title\": \"The Dispossessed\", \"author\": \"Le Guin\", \"year\": 1974}");
    assertThat(created.status()).isEqualTo(201);
    assertThat(map(created)).containsEntry("result", "created").containsEntry("_id", "1");
    assertThat(
            call("PUT", "/books/_doc/1", "{\"title\": \"The Dispossessed\", \"year\": 1975}")
                .status())
        .isEqualTo(200);

    final Map<String, Object> fetched = map(call("GET", "/books/_doc/1", null));
    assertThat(fetched).containsEntry("found", true);
    assertThat(obj(fetched.get("_source"))).containsEntry("year", 1975);

    final Reply updated =
        call("POST", "/books/_update/1", "{\"doc\": {\"author\": \"Ursula K. Le Guin\"}}");
    assertThat(updated.status()).isEqualTo(200);
    assertThat(obj(map(call("GET", "/books/_doc/1", null)).get("_source")))
        .containsEntry("author", "Ursula K. Le Guin")
        .containsEntry("year", 1975);

    final Reply generated = call("POST", "/books/_doc", "{\"title\": \"Anonymous\"}");
    assertThat(generated.status()).isEqualTo(201);
    assertThat(map(generated).get("_id").toString()).isNotBlank();

    assertThat(call("DELETE", "/books/_doc/1", null).status()).isEqualTo(200);
    final Reply gone = call("GET", "/books/_doc/1", null);
    assertThat(gone.status()).isEqualTo(404);
    assertThat(obj(map(gone).get("error"))).containsEntry("type", "not_found_exception");
    assertThat(call("DELETE", "/books/_doc/1", null).status()).isEqualTo(404);
  }

  @Test
  void invalid_documents_are_rejected_with_a_clear_error() throws Exception {
    createBooks();
    final Reply wrongType = call("PUT", "/books/_doc/1", "{\"year\": \"nineteen seventy\"}");
    assertThat(wrongType.status()).isEqualTo(400);
    assertThat(obj(map(wrongType).get("error"))).containsEntry("type", "mapping_exception");
    assertThat(obj(map(wrongType).get("error")).get("reason").toString()).contains("year");
    assertThat(call("PUT", "/books/_doc/2", null).status()).isEqualTo(400);
    assertThat(call("PUT", "/books/_doc/3", "{\"title\": ").status()).isEqualTo(400);
    assertThat(call("PUT", "/books/_doc/4", "[1, 2]").status()).isEqualTo(400);
    assertThat(call("POST", "/books/_update/9", "{\"doc\": {\"year\": 1}}").status())
        .isEqualTo(404);
    assertThat(call("POST", "/books/_update/9", "{\"nope\": {}}").status()).isEqualTo(400);
  }

  @Test
  void a_document_over_the_size_limit_is_a_400() throws Exception {
    assertThat(call("PUT", "/small", "{\"settings\": {\"max_document_bytes\": 1000}}").status())
        .isEqualTo(200);
    final Reply big = call("PUT", "/small/_doc/1", "{\"text\": \"" + "x".repeat(3000) + "\"}");
    assertThat(big.status()).isEqualTo(400);
    assertThat(obj(map(big).get("error")).get("reason").toString()).contains("larger than 1000");
  }

  @Test
  void search_returns_hits_scores_sorting_aggregations_and_highlights() throws Exception {
    createBooks();
    call(
        "POST",
        "/_bulk?refresh=true",
        """
        {"index": {"_index": "books", "_id": "1"}}
        {"title": "The Left Hand of Darkness", "author": "Le Guin", "year": 1969, "added": "2020-01-10"}
        {"index": {"_index": "books", "_id": "2"}}
        {"title": "The Dispossessed", "author": "Le Guin", "year": 1974, "added": "2020-03-05"}
        {"index": {"_index": "books", "_id": "3"}}
        {"title": "Dune", "author": "Herbert", "year": 1965, "added": "2021-07-01"}
        """);
    final Reply reply =
        call(
            "POST",
            "/books/_search",
            """
            {"query": {"bool": {"must": [{"match": {"title": "dispossessed darkness"}}],
                                "filter": [{"range": {"year": {"gte": 1960}}}]}},
             "sort": [{"year": "desc"}],
             "aggs": {"authors": {"terms": {"field": "author"}},
                      "years": {"stats": {"field": "year"}}},
             "highlight": {"fields": {"title": {}}}}
            """);
    assertThat(reply.status()).isEqualTo(200);
    final Map<String, Object> body = map(reply);
    final Map<String, Object> hits = obj(body.get("hits"));
    assertThat(obj(hits.get("total"))).containsEntry("value", 2).containsEntry("relation", "eq");
    final List<Map<String, Object>> results = list(hits.get("hits"));
    assertThat(results).extracting(h -> h.get("_id")).containsExactly("2", "1");
    assertThat(results.get(0).get("_score")).as("sorted by a field, so no score").isNull();
    assertThat(results.get(0).get("sort")).isEqualTo(List.of(1974));
    assertThat(obj(results.get(0).get("highlight")).get("title"))
        .isEqualTo(List.of("The <em>Dispossessed</em>"));
    final Map<String, Object> aggregations = obj(body.get("aggregations"));
    assertThat(list(obj(aggregations.get("authors")).get("buckets")))
        .containsExactly(Map.of("key", "Le Guin", "doc_count", 2));
    assertThat(obj(aggregations.get("years")))
        .containsEntry("count", 2)
        .containsEntry("max", 1974.0);
  }

  @Test
  void scored_searches_report_the_score_and_the_maximum() throws Exception {
    createBooks();
    call("PUT", "/books/_doc/1?refresh=true", "{\"title\": \"alpha beta\"}");
    final Map<String, Object> hits =
        obj(
            map(call("GET", "/books/_search", "{\"query\": {\"match\": {\"title\": \"alpha\"}}}"))
                .get("hits"));
    assertThat((Double) hits.get("max_score")).isPositive();
    assertThat((Double) list(hits.get("hits")).get(0).get("_score"))
        .isEqualTo(hits.get("max_score"));
  }

  @Test
  void malformed_searches_and_unknown_indexes_have_precise_errors() throws Exception {
    createBooks();
    final Reply badQuery =
        call("POST", "/books/_search", "{\"query\": {\"wildcard\": {\"title\": \"a*\"}}}");
    assertThat(badQuery.status()).isEqualTo(400);
    assertThat(obj(map(badQuery).get("error"))).containsEntry("type", "query_parsing_exception");
    assertThat(obj(map(badQuery).get("error")).get("reason").toString())
        .contains("unknown query type [wildcard]");

    assertThat(call("POST", "/books/_search", "{\"sort\": [\"ghost\"]}").status()).isEqualTo(400);
    assertThat(
            call(
                    "POST",
                    "/books/_search",
                    "{\"aggs\": {\"a\": {\"terms\": {\"field\": \"title\"}}}}")
                .status())
        .isEqualTo(400);
    assertThat(call("POST", "/books/_search", "{\"query\": ").status()).isEqualTo(400);
    assertThat(call("POST", "/books/_search", "{\"size\": -1}").status()).isEqualTo(400);

    final Reply missing = call("POST", "/nothing/_search", "{}");
    assertThat(missing.status()).isEqualTo(404);
    assertThat(obj(map(missing).get("error"))).containsEntry("type", "not_found_exception");
    assertThat(call("GET", "/nothing/_doc/1", null).status()).isEqualTo(404);
    assertThat(call("PUT", "/nothing/_doc/1", "{}").status()).isEqualTo(404);
  }

  @Test
  void bulk_reports_every_item_and_marks_errors() throws Exception {
    createBooks();
    final Reply reply =
        call(
            "POST",
            "/books/_bulk",
            """
            {"index": {"_id": "a"}}
            {"title": "first", "year": 2000}
            {"index": {"_id": "b"}}
            {"year": "not a year"}
            {"update": {"_id": "a"}}
            {"doc": {"year": 2001}}
            {"update": {"_id": "missing"}}
            {"doc": {"year": 1}}
            {"delete": {"_id": "a"}}
            {"delete": {"_id": "never"}}
            """);
    assertThat(reply.status()).isEqualTo(200);
    final Map<String, Object> body = map(reply);
    assertThat(body).containsEntry("errors", true);
    final List<Map<String, Object>> items = list(body.get("items"));
    assertThat(items).hasSize(6);
    assertThat(obj(items.get(0).get("index")))
        .containsEntry("status", 201)
        .containsEntry("result", "created");
    assertThat(obj(items.get(1).get("index"))).containsEntry("status", 400);
    assertThat(obj(obj(items.get(1).get("index")).get("error")))
        .containsEntry("type", "mapping_exception");
    assertThat(obj(items.get(2).get("update"))).containsEntry("status", 200);
    assertThat(obj(items.get(3).get("update"))).containsEntry("status", 404);
    assertThat(obj(items.get(4).get("delete"))).containsEntry("result", "deleted");
    assertThat(obj(items.get(5).get("delete"))).containsEntry("result", "not_found");
  }

  @Test
  void bulk_can_target_several_indexes_and_rejects_malformed_bodies() throws Exception {
    call("PUT", "/one", null);
    call("PUT", "/two", null);
    final Reply reply =
        call(
            "POST",
            "/_bulk",
            """
            {"index": {"_index": "one", "_id": "1"}}
            {"n": 1}
            {"index": {"_index": "two", "_id": "1"}}
            {"n": 2}
            {"index": {"_index": "ghost", "_id": "1"}}
            {"n": 3}
            """);
    final List<Map<String, Object>> items = list(map(reply).get("items"));
    assertThat(obj(items.get(0).get("index")))
        .containsEntry("_index", "one")
        .containsEntry("status", 201);
    assertThat(obj(items.get(1).get("index"))).containsEntry("_index", "two");
    assertThat(obj(items.get(2).get("index"))).containsEntry("status", 404);
    assertThat(call("POST", "/_bulk", "{\"index\": {\"_id\": \"1\"}}\n{\"a\": 1}").status())
        .isEqualTo(400);
    assertThat(call("POST", "/one/_bulk", "{\"index\": {}}").status()).isEqualTo(400);
    assertThat(call("POST", "/one/_bulk", "{\"create\": {\"_id\": \"1\"}}\n{\"a\": 1}").status())
        .isEqualTo(400);
    assertThat(call("POST", "/one/_bulk", "{\"update\": {}}\n{\"doc\": {}}").status())
        .isEqualTo(400);
    assertThat(call("POST", "/one/_bulk", "garbage").status()).isEqualTo(400);
  }

  @Test
  void refresh_flush_force_merge_and_stats_endpoints_work() throws Exception {
    call("PUT", "/ops", null);
    for (int i = 0; i < 5; i++) {
      call("PUT", "/ops/_doc/" + i + "?refresh=true", "{\"n\": " + i + "}");
    }
    assertThat(obj(map(call("GET", "/ops/_stats", null))).get("segments")).isEqualTo(5);
    assertThat(call("POST", "/ops/_forcemerge?max_num_segments=1", null).status()).isEqualTo(200);
    assertThat(call("POST", "/ops/_flush", null).status()).isEqualTo(200);
    assertThat(call("POST", "/ops/_refresh", null).status()).isEqualTo(200);
    final Map<String, Object> stats = map(call("GET", "/ops/_stats", null));
    assertThat(stats).containsEntry("segments", 1).containsEntry("docs", 5);
    assertThat(call("POST", "/ops/_forcemerge?max_num_segments=zero", null).status())
        .isEqualTo(400);
    assertThat(call("POST", "/nope/_refresh", null).status()).isEqualTo(404);
  }

  @Test
  void documents_are_searchable_only_after_a_refresh_but_readable_at_once() throws Exception {
    call("PUT", "/live", null);
    call("PUT", "/live/_doc/1", "{\"text\": \"hello\"}");
    assertThat(call("GET", "/live/_doc/1", null).status()).isEqualTo(200);
    final Map<String, Object> before =
        obj(
            map(call("POST", "/live/_search", "{\"query\": {\"match\": {\"text\": \"hello\"}}}"))
                .get("hits"));
    assertThat(obj(before.get("total"))).containsEntry("value", 0);
    call("POST", "/live/_refresh", null);
    final Map<String, Object> after =
        obj(
            map(call("POST", "/live/_search", "{\"query\": {\"match\": {\"text\": \"hello\"}}}"))
                .get("hits"));
    assertThat(obj(after.get("total"))).containsEntry("value", 1);
  }

  @Test
  void unknown_routes_get_a_json_404() throws Exception {
    final Reply reply = call("GET", "/a/b/c/d", null);
    assertThat(reply.status()).isEqualTo(404);
    assertThat(reply.contentType()).contains("application/json");
    assertThat(obj(map(reply).get("error"))).containsEntry("type", "no_handler_exception");
  }
}
