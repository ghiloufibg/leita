package dev.leita.core;

public class LeitaIndexException extends RuntimeException {

  public LeitaIndexException(final String message) {
    super(message);
  }

  public LeitaIndexException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
