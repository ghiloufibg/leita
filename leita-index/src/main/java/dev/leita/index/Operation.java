package dev.leita.index;

import java.util.Map;

/**
 * A write request. INDEX and DELETE are what the translog records; UPDATE carries a partial
 * document that is merged into the current one and is logged as the resulting INDEX.
 */
public record Operation(Type type, String id, Map<String, Object> source) {

  public enum Type {
    INDEX,
    DELETE,
    UPDATE
  }

  public static Operation index(final String id, final Map<String, Object> source) {
    return new Operation(Type.INDEX, id, source);
  }

  public static Operation delete(final String id) {
    return new Operation(Type.DELETE, id, null);
  }

  public static Operation update(final String id, final Map<String, Object> partial) {
    return new Operation(Type.UPDATE, id, partial);
  }
}
