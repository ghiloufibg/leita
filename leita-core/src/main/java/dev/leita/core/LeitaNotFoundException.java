package dev.leita.core;

public class LeitaNotFoundException extends RuntimeException {

  public LeitaNotFoundException(final String message) {
    super(message);
  }

  public LeitaNotFoundException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
