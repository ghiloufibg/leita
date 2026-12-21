package dev.leita.engine;

/** Outcome of one write: what happened to the id, or the error that rejected it. */
public record BulkResult(String id, Outcome outcome, RuntimeException error) {

  public enum Outcome {
    CREATED,
    UPDATED,
    DELETED,
    NOT_FOUND,
    FAILED
  }

  public boolean failed() {
    return outcome == Outcome.FAILED;
  }
}
