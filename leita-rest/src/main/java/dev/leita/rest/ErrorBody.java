package dev.leita.rest;

import com.fasterxml.jackson.core.JsonProcessingException;
import dev.leita.core.LeitaCorruptionException;
import dev.leita.core.LeitaIndexException;
import dev.leita.core.LeitaMappingException;
import dev.leita.core.LeitaNotFoundException;
import dev.leita.core.LeitaQueryException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Maps a failure to its HTTP status and the JSON error body the API returns. */
final class ErrorBody {

  private final int status;
  private final Map<String, Object> body;

  private ErrorBody(final int status, final String type, final String reason) {
    this.status = status;
    final Map<String, Object> error = new LinkedHashMap<>();
    error.put("type", type);
    error.put("reason", reason);
    this.body = new LinkedHashMap<>();
    body.put("error", error);
    body.put("status", status);
  }

  static ErrorBody of(final int status, final String type, final String reason) {
    return new ErrorBody(status, type, reason);
  }

  static ErrorBody from(final Throwable failure) {
    return switch (failure) {
      case LeitaNotFoundException e -> new ErrorBody(404, "not_found_exception", e.getMessage());
      case LeitaQueryException e -> new ErrorBody(400, "query_parsing_exception", e.getMessage());
      case LeitaMappingException e -> new ErrorBody(400, "mapping_exception", e.getMessage());
      case LeitaIndexException e -> new ErrorBody(400, "index_exception", e.getMessage());
      case LeitaCorruptionException e -> new ErrorBody(500, "corruption_exception", e.getMessage());
      case JsonProcessingException e ->
          new ErrorBody(400, "parse_exception", "malformed JSON: " + e.getOriginalMessage());
      case BadRequestException e ->
          new ErrorBody(400, "illegal_argument_exception", e.getMessage());
      default -> new ErrorBody(500, "internal_error", "the request could not be processed");
    };
  }

  int status() {
    return status;
  }

  Map<String, Object> body() {
    return body;
  }
}
