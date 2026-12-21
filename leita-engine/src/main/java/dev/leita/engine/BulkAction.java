package dev.leita.engine;

import java.util.Map;

/** One item of a bulk request. An index action without an id gets a generated one. */
public record BulkAction(Type type, String id, Map<String, Object> source) {

  public enum Type {
    INDEX,
    UPDATE,
    DELETE
  }

  public static BulkAction index(final String id, final Map<String, Object> source) {
    return new BulkAction(Type.INDEX, id, source);
  }

  public static BulkAction update(final String id, final Map<String, Object> partial) {
    return new BulkAction(Type.UPDATE, id, partial);
  }

  public static BulkAction delete(final String id) {
    return new BulkAction(Type.DELETE, id, null);
  }
}
