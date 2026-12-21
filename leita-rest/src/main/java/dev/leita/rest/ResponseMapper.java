package dev.leita.rest;

import dev.leita.engine.BulkResult;
import dev.leita.engine.IndexStats;
import dev.leita.search.SearchResponse;
import dev.leita.search.agg.AggregationResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds the JSON documents of the API from engine results; Jackson only serializes them. */
final class ResponseMapper {

  private ResponseMapper() {}

  static Map<String, Object> search(final String index, final SearchResponse response) {
    final List<Object> hits = new ArrayList<>();
    double maxScore = Double.NaN;
    for (final SearchResponse.Hit hit : response.hits()) {
      final Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("_index", index);
      entry.put("_id", hit.id());
      entry.put("_score", Double.isNaN(hit.score()) ? null : hit.score());
      if (hit.source() != null) {
        entry.put("_source", hit.source());
      }
      if (!hit.sortValues().isEmpty()) {
        entry.put("sort", hit.sortValues());
      }
      if (!hit.highlight().isEmpty()) {
        entry.put("highlight", hit.highlight());
      }
      hits.add(entry);
      if (!Double.isNaN(hit.score()) && (Double.isNaN(maxScore) || hit.score() > maxScore)) {
        maxScore = hit.score();
      }
    }
    final Map<String, Object> total = new LinkedHashMap<>();
    total.put("value", response.totalHits());
    total.put("relation", "eq");
    final Map<String, Object> hitsBody = new LinkedHashMap<>();
    hitsBody.put("total", total);
    hitsBody.put("max_score", Double.isNaN(maxScore) ? null : maxScore);
    hitsBody.put("hits", hits);
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("took", response.tookMillis());
    body.put("hits", hitsBody);
    if (!response.aggregations().isEmpty()) {
      final Map<String, Object> aggregations = new LinkedHashMap<>();
      response
          .aggregations()
          .forEach((name, result) -> aggregations.put(name, aggregation(result)));
      body.put("aggregations", aggregations);
    }
    return body;
  }

  private static Map<String, Object> aggregation(final AggregationResult result) {
    final Map<String, Object> body = new LinkedHashMap<>();
    switch (result) {
      case AggregationResult.TermsResult terms -> {
        body.put("doc_count_error_upper_bound", 0);
        body.put("sum_other_doc_count", terms.sumOtherDocCount());
        body.put("buckets", buckets(terms.buckets()));
      }
      case AggregationResult.RangeResult range -> body.put("buckets", buckets(range.buckets()));
      case AggregationResult.HistogramResult histogram ->
          body.put("buckets", buckets(histogram.buckets()));
      case AggregationResult.StatsResult stats -> {
        body.put("count", stats.count());
        body.put("min", stats.min());
        body.put("max", stats.max());
        body.put("avg", stats.avg());
        body.put("sum", stats.sum());
      }
    }
    return body;
  }

  private static List<Object> buckets(final List<AggregationResult.Bucket> buckets) {
    final List<Object> out = new ArrayList<>();
    for (final AggregationResult.Bucket bucket : buckets) {
      final Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("key", bucket.key());
      entry.put("doc_count", bucket.docCount());
      out.add(entry);
    }
    return out;
  }

  static String resultName(final BulkResult result) {
    return switch (result.outcome()) {
      case CREATED -> "created";
      case UPDATED -> "updated";
      case DELETED -> "deleted";
      case NOT_FOUND -> "not_found";
      case FAILED -> "failed";
    };
  }

  static Map<String, Object> stats(final IndexStats stats) {
    final Map<String, Object> body = new LinkedHashMap<>();
    body.put("index", stats.name());
    body.put("docs", stats.documents());
    body.put("deleted_docs", stats.deletedDocuments());
    body.put("buffered_docs", stats.bufferedDocuments());
    body.put("segments", stats.segments());
    body.put("size_in_bytes", stats.sizeBytes());
    body.put("commit_generation", stats.commitGeneration());
    return body;
  }
}
