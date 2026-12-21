package dev.leita.core;

public class LeitaQueryException extends RuntimeException {

  public LeitaQueryException(final String message) {
    super(message);
  }

  public LeitaQueryException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
