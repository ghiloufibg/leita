package dev.leita.core;

public class LeitaCorruptionException extends RuntimeException {

  public LeitaCorruptionException(final String message) {
    super(message);
  }

  public LeitaCorruptionException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
