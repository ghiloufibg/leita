package dev.leita.core;

public class LeitaMappingException extends RuntimeException {

  public LeitaMappingException(final String message) {
    super(message);
  }

  public LeitaMappingException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
